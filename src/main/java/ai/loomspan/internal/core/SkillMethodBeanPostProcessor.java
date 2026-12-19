package ai.loomspan.internal.core;

import ai.loomspan.api.SkillKind;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JavaType;
import ai.loomspan.api.SkillMethod;
import ai.loomspan.api.SkillExecutor;
import ai.loomspan.api.extensions.v1.SkillExecutorInvocation;
import ai.loomspan.api.SkillParam;
import ai.loomspan.internal.runtime.input.SkillInputContract;
import ai.loomspan.internal.schema.CanonicalSchema;
import ai.loomspan.internal.serialization.LoomspanMethodInputSchemaGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.BridgeMethodResolver;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class SkillMethodBeanPostProcessor implements BeanPostProcessor, BeanFactoryAware
{
    private static final Logger log = LoggerFactory.getLogger(SkillMethodBeanPostProcessor.class);

    private final Map<String, CapabilityMetadata> capabilitiesByName = new LinkedHashMap<>();
    private final Map<String, SkillExecutorRegistration> executorsByName = new LinkedHashMap<>();
    private final ObjectMapper objectMapper;
    private final JavaSkillInvoker javaInvoker;
    private final LoomspanMethodInputSchemaGenerator schemaGenerator;
    private final Set<String> processedBeanNames = ConcurrentHashMap.newKeySet();
    private BeanFactory beanFactory;
    private final List<Declaration> declarations = new ArrayList<>();
    private boolean discoveryComplete;
    private record Declaration(String beanName, Method method, Method contractMethod,
            ai.loomspan.internal.security.SkillAccessPolicy policy) {}

    public synchronized void completeDiscovery()
    {
        if (discoveryComplete) return;
        if (beanFactory instanceof org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory)
        {
            for (String name : factory.getBeanDefinitionNames())
            {
                if (name.startsWith("scopedTarget.")) continue;
                Class<?> type = factory.getType(name);
                if (type != null && !MethodIntrospector.selectMethods(type,
                        (MethodIntrospector.MetadataLookup<Boolean>) method -> hasDeclaration(method) ? Boolean.TRUE : null).isEmpty())
                {
                    Object bean = factory.getBean(name);
                    postProcessAfterInitialization(bean, name);
                }
            }
            var verifier = new ai.loomspan.internal.security.Jsr250EnforcementVerifier(beanFactory);
            for (Declaration declaration : declarations)
            {
                Object bean = factory.getBean(declaration.beanName());
                int modifiers = declaration.method().getModifiers();
                if (AopUtils.isCglibProxy(bean) && (java.lang.reflect.Modifier.isPrivate(modifiers)
                        || java.lang.reflect.Modifier.isFinal(modifiers) || java.lang.reflect.Modifier.isStatic(modifiers)))
                {
                    throw new IllegalStateException("Java skill '" + declaration.beanName() + "#"
                            + declaration.method().toGenericString() + "' cannot safely invoke a private, final, or static method"
                            + " through a CGLIB proxy; expose a proxyable instance method or use an interface-based Spring proxy");
                }
                Method invocableMethod = JavaSkillInvoker.selectRuntimeInvocableMethod(declaration.method(), declaration.contractMethod(), bean.getClass());
                verifier.verify(bean, declaration.method(), invocableMethod, AopUtils.getTargetClass(bean),
                        declaration.policy(), declaration.beanName());
            }
        }
        discoveryComplete = true;
    }

    public synchronized List<CapabilityMetadata> capabilities()
    {
        completeDiscovery();
        return List.copyOf(capabilitiesByName.values());
    }


    public synchronized List<SkillExecutorRegistration> executors()
    {
        completeDiscovery();
        return List.copyOf(executorsByName.values());
    }

    private static boolean hasDeclaration(Method method)
    {
        return AnnotatedElementUtils.findMergedAnnotation(method, SkillMethod.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SkillExecutor.class) != null;
    }

    public SkillMethodBeanPostProcessor()
    {
        this(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().applicationConversion(),
                ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree());
    }

    public static SkillMethodBeanPostProcessor create(ObjectMapper applicationMapper,
            ObjectMapper schemaMapper)
    {
        return new SkillMethodBeanPostProcessor(applicationMapper, schemaMapper);
    }

    private SkillMethodBeanPostProcessor(ObjectMapper objectMapper, ObjectMapper schemaMapper)
    {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.javaInvoker = new JavaSkillInvoker(objectMapper);
        this.schemaGenerator = new LoomspanMethodInputSchemaGenerator(objectMapper,
                Objects.requireNonNull(schemaMapper, "schemaMapper must not be null"));
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException
    {
        this.beanFactory = Objects.requireNonNull(beanFactory, "beanFactory must not be null");
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException
    {
        if (beanName.startsWith("scopedTarget.")) return bean;
        synchronized (processedBeanNames)
        {
            if (processedBeanNames.contains(beanName))
            {
                return bean;
            }

            if (discoverAndRegisterSkills(bean, beanName))
            {
                processedBeanNames.add(beanName);
            }
        }
        return bean;
    }

    private boolean discoverAndRegisterSkills(Object bean, String beanName)
    {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        Map<Method, Boolean> discovered = MethodIntrospector.selectMethods(targetClass,
                (MethodIntrospector.MetadataLookup<Boolean>) method -> hasDeclaration(method) ? Boolean.TRUE : null);
        List<Method> canonicalMethods = discovered.keySet().stream()
                .map(BridgeMethodResolver::findBridgedMethod)
                .filter(method -> !method.isBridge() && !method.isSynthetic())
                .distinct().sorted(java.util.Comparator.comparing(Method::toGenericString)).toList();
        for (Method method : canonicalMethods)
        {
            Method contract = resolveContractMethod(beanName, targetClass, method);
            SkillExecutor executor = AnnotatedElementUtils.findMergedAnnotation(method, SkillExecutor.class);
            if (executor == null) executor = AnnotatedElementUtils.findMergedAnnotation(contract, SkillExecutor.class);
            if (executor != null) registerExecutor(beanName, targetClass, method, contract, executor);
            else
            {
                SkillMethod skill = AnnotatedElementUtils.findMergedAnnotation(method, SkillMethod.class);
                if (skill == null) skill = AnnotatedElementUtils.findMergedAnnotation(contract, SkillMethod.class);
                registerSkillMethod(beanName, targetClass, method, contract, skill);
            }
        }
        return !canonicalMethods.isEmpty();
    }

    private SkillIdentity identity(String beanName, Method method, String namespace, String localName, String role)
    {
        try { return new SkillIdentity(namespace, localName.isEmpty() ? method.getName() : localName); }
        catch (IllegalArgumentException ex)
        {
            throw new IllegalArgumentException("Invalid @" + role + " namespace/name at " + beanName + "#"
                    + method.toGenericString() + ": " + ex.getMessage()
                    + ". Supply a valid annotation name or rename the Java method. Provide a valid annotation namespace.", ex);
        }
    }

    private void registerExecutor(String beanName, Class<?> targetClass, Method method, Method contract, SkillExecutor annotation)
    {
        if (method.getParameterCount() != 1 || method.getParameterTypes()[0] != SkillExecutorInvocation.class || method.isVarArgs())
            throw new IllegalStateException("Invalid @SkillExecutor contract at " + beanName + "#" + method.toGenericString()
                    + ": requires exactly one SkillExecutorInvocation parameter");
        SkillIdentity identity = identity(beanName, method, annotation.namespace(), annotation.name(), "SkillExecutor");
        var policy = new ai.loomspan.internal.security.SkillAccessPolicyResolver().resolve(method, targetClass);
        var registration = new SkillExecutorRegistration(identity, annotation.config(), policy,
                new SkillSource(null, beanName, method.toGenericString(), null),
                invocation -> javaInvoker.invoke(beanFactory, beanName, method, contract, identity.toString(),
                        new Object[] { Objects.requireNonNull(invocation, "invocation must not be null") }));
        var existing = executorsByName.putIfAbsent(identity.toString(), registration);
        if (existing != null)
            throw new CapabilityCollisionException("Executor with name '" + identity + "' is already registered at "
                    + existing.source() + "; conflicting declaration at " + registration.source());
        declarations.add(new Declaration(beanName, method, contract, policy));
    }

    private void registerSkillMethod(String beanName, Class<?> targetClass, Method method, Method contractMethod, SkillMethod annotation)
    {
        validateSkillParameters(beanName, method, contractMethod);
        String capabilityDescription = annotation.description().isBlank() ? method.getName() : annotation.description();
        List<JavaType> parameterTypes = schemaGenerator.parameterTypes(method, targetClass);
        CanonicalSchema schema = schemaGenerator.generate(method, contractMethod, parameterTypes);
        String inputSchema = schema.tree().toString();
        String location = beanName + "#" + method.toGenericString();
        SkillIdentity identity = identity(beanName, method, annotation.namespace(), annotation.name(), "SkillMethod");
        String name = identity.toString();
        CapabilityInvoker invoker = arguments -> invokeSkillMethod(beanName, method, contractMethod, parameterTypes, name, arguments);
        var policy = new ai.loomspan.internal.security.SkillAccessPolicyResolver()
                .resolve(method, targetClass);
        CapabilityMetadata metadata = new CapabilityMetadata(location, identity, capabilityDescription,
                SkillExecutionDescriptor.none(), policy, invoker, SkillKind.JAVA,
                new CapabilityToolDescriptor(name, capabilityDescription, inputSchema, null),
                new SkillInputContract(SkillInputContract.SkillInputContractKind.JAVA_REFLECTED, schema),
                new SkillSource(null, beanName, method.toGenericString(), null));
        CapabilityMetadata existing = capabilitiesByName.putIfAbsent(name, metadata);
        if (existing != null)
        {
            throw new CapabilityCollisionException("Capability with name '" + name
                    + "' is already registered at " + existing.id()
                    + "; conflicting declaration at " + metadata.id());
        }
        declarations.add(new Declaration(beanName, method, contractMethod, policy));
    }

    private void validateSkillParameters(String beanName, Method method, Method contractMethod)
    {
        Parameter[] parameters = method.getParameters();
        Parameter[] contractParameters = contractMethod.getParameters();
        for (int index = 0; index < parameters.length; index++)
        {
            SkillParam skillParam = contractParameters[index].getAnnotation(SkillParam.class);
            if (skillParam == null)
            {
                skillParam = parameters[index].getAnnotation(SkillParam.class);
            }
            if (skillParam != null && !skillParam.required() && parameters[index].getType().isPrimitive())
            {
                throw new IllegalStateException("Invalid @SkillParam contract on bean '" + beanName
                        + "' for method '" + method.getName() + "', parameter '"
                        + contractParameters[index].getName() + "': required=false cannot be used with primitive "
                        + parameters[index].getType().getTypeName()
                        + " because an omitted value binds to null; use the boxed type or mark the parameter required.");
            }
        }
    }

    private Method resolveContractMethod(String beanName, Class<?> targetClass, Method canonicalMethod)
    {
        List<Method> interfaceContracts = ClassUtils.getAllInterfacesForClassAsSet(targetClass).stream()
                .flatMap(type -> java.util.Arrays.stream(type.getMethods()))
                .filter(SkillMethodBeanPostProcessor::hasDeclaration)
                .filter(candidate -> JavaSkillInvoker.mapsToCanonicalMethod(candidate, targetClass, canonicalMethod))
                .distinct().sorted(java.util.Comparator.comparing(Method::toGenericString)).toList();
        List<Method> allDeclarations = new ArrayList<>(interfaceContracts);
        allDeclarations.add(canonicalMethod);
        boolean callable = allDeclarations.stream().anyMatch(method ->
                AnnotatedElementUtils.findMergedAnnotation(method, SkillMethod.class) != null);
        boolean executor = allDeclarations.stream().anyMatch(method ->
                AnnotatedElementUtils.findMergedAnnotation(method, SkillExecutor.class) != null);
        if (callable && executor)
            throw new IllegalStateException("Conflicting @SkillMethod and @SkillExecutor roles on bean '" + beanName
                    + "' for " + canonicalMethod.toGenericString() + ": " + allDeclarations);
        if (interfaceContracts.size() > 1 && interfaceContracts.stream().skip(1)
                .anyMatch(candidate -> !contractsEquivalent(interfaceContracts.getFirst(), candidate)))
            throw new IllegalStateException("Invalid Java contract on bean '" + beanName + "' for method '"
                    + canonicalMethod.getName() + "': annotated interfaces declare incompatible method or parameter metadata: "
                    + interfaceContracts + ". Consolidate the declarations into one public interface contract.");
        if (canonicalMethod.isAnnotationPresent(SkillExecutor.class)) return canonicalMethod;
        if (canonicalMethod.isAnnotationPresent(SkillMethod.class)
                && interfaceContracts.stream().noneMatch(this::hasSkillParameterMetadata)) return canonicalMethod;
        return interfaceContracts.stream().filter(this::hasSkillParameterMetadata).findFirst()
                .orElseGet(() -> interfaceContracts.stream().findFirst().orElse(canonicalMethod));
    }

    private boolean contractsEquivalent(Method left, Method right)
    {
        if (!Objects.equals(
                AnnotatedElementUtils.findMergedAnnotation(left, SkillMethod.class),
                AnnotatedElementUtils.findMergedAnnotation(right, SkillMethod.class)))
        {
            return false;
        }

        SkillExecutor leftExecutor = AnnotatedElementUtils.findMergedAnnotation(left, SkillExecutor.class);
        SkillExecutor rightExecutor = AnnotatedElementUtils.findMergedAnnotation(right, SkillExecutor.class);
        if (!Objects.equals(leftExecutor, rightExecutor)) return false;
        if (leftExecutor != null) return true;

        Parameter[] leftParameters = left.getParameters();
        Parameter[] rightParameters = right.getParameters();
        if (leftParameters.length != rightParameters.length)
        {
            return false;
        }

        for (int index = 0; index < leftParameters.length; index++)
        {
            if (!leftParameters[index].getName().equals(rightParameters[index].getName())
                    || !Objects.equals(
                            leftParameters[index].getAnnotation(SkillParam.class),
                            rightParameters[index].getAnnotation(SkillParam.class)))
            {
                return false;
            }
        }
        return true;
    }

    private boolean hasSkillParameterMetadata(Method method)
    {
        return java.util.Arrays.stream(method.getParameters())
                .anyMatch(parameter -> parameter.isAnnotationPresent(SkillParam.class));
    }

    private Object invokeSkillMethod(String beanName,
            Method method,
            Method contractMethod,
            List<JavaType> parameterTypes,
            String skillName,
            Map<String, Object> arguments)
    {
        Map<String, Object> safeArguments = arguments == null ? Map.of() : arguments;
        ArrayList<InputStream> openedStreams = new ArrayList<>();

        try
        {
            Object[] invocationArguments = bindArguments(method, contractMethod, parameterTypes, safeArguments, openedStreams);
            return javaInvoker.invoke(beanFactory, beanName, method, contractMethod, skillName, invocationArguments);
        }
        finally
        {
            closeStreams(skillName, openedStreams);
        }
    }

    private Object[] bindArguments(Method method,
            Method contractMethod,
            List<JavaType> parameterTypes,
            Map<String, Object> arguments,
            List<InputStream> openedStreams)
    {
        Parameter[] parameters = method.getParameters();
        Parameter[] contractParameters = contractMethod.getParameters();
        Object[] bound = new Object[parameters.length];

        for (int index = 0; index < parameters.length; index++)
        {
            if (parameterTypes.get(index).getRawClass() == ai.loomspan.api.SkillResources.class)
            {
                var session = ExecutionBindingScope.requireCurrent().session();
                bound[index] = beanFactory.getBean(ai.loomspan.internal.vfs.RefResolver.class).resources(session);
                continue;
            }
            Parameter parameter = parameters[index];
            Parameter contractParameter = contractParameters[index];
            Object rawValue = arguments.get(contractParameter.getName());
            SkillParam skillParam = contractParameter.getAnnotation(SkillParam.class);
            if (skillParam == null)
            {
                skillParam = parameter.getAnnotation(SkillParam.class);
            }
            if (rawValue == null && skillParam != null && !skillParam.required())
            {
                bound[index] = null;
                continue;
            }
            bound[index] = convertArgument(parameter, parameterTypes.get(index), rawValue, openedStreams);
        }
        return bound;
    }

    private Object convertArgument(Parameter parameter, JavaType type, Object value, List<InputStream> streams)
    {
        return new JavaResourceInputBinder(objectMapper, beanFactory, streams).bind(value, type, parameter.getName());
    }
    private void closeStreams(String capabilityName, List<InputStream> openedStreams)
    {
        for (InputStream stream : openedStreams)
        {
            try
            {
                stream.close();
            }
            catch (IOException ex)
            {
                log.warn("Capability '{}' failed while closing opened ref stream", capabilityName, ex);
            }
        }
    }
}
