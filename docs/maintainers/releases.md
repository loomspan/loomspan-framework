# Framework releases

Run these commands from the Framework root. Use `./mvnw.cmd` on Windows. Read the current
[version script](../../scripts/loomspan_version.py),
[Framework CI workflow](../../.github/workflows/framework-ci.yml), and
[Maven Central Release workflow](../../.github/workflows/publish.yml) before a
release. Publication requires explicit maintainer authorization.

## Prepare and verify

1. Choose the release version and next development version. Normal development
   uses `<release-version>-SNAPSHOT`; a release uses `<release-version>` and its
   annotated tag is `v<release-version>`.
2. Start from a clean worktree and check Framework-owned versions:

   ```bash
   python scripts/loomspan_version.py check
   python scripts/loomspan_version.py set <release-version>
   ```

   Skip `set` if already on that version. It replaces the exact current version in
   Framework-owned tracked text files, including root skill metadata, and refreshes
   the artifact fixture's byte length. Review the complete diff before committing.
3. Verify before committing:

   ```bash
   python scripts/loomspan_version.py check
   python -m unittest discover scripts/tests -v
   python -m pip install uv==0.11.7
   uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan
   uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs
   uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-install
   pwsh -File ./ai/scripts/install-jslt.ps1
   ./mvnw --batch-mode --no-transfer-progress clean verify
   ./mvnw --batch-mode --no-transfer-progress -Prelease -DskipTests -Dgpg.skip=true verify
   ```

   Inspect the binary, sources and Javadoc JARs under `target/`. The local Maven
   checks verify the starter and release archives without publishing credentials.
4. Commit the reviewed release changes and push the release commit to `main`.
   Manually run **Maven Central Release** on that commit. Require its preflight
   and **Framework CI** to pass for the exact commit before tagging.

## Tag, publish and confirm

Retire the legacy Console tag publisher in PR 2.5.14 before pushing a Framework
release tag. After release authorization, create and push the tag from the clean,
committed release worktree:

```bash
python scripts/loomspan_version.py tag <release-version>
git push origin main v<release-version>
```

`tag` requires matching Framework versions and a clean worktree. It creates an
annotated release tag locally. A pushed matching tag starts Maven Central Release.

The Maven `release` profile attaches sources and Javadoc and signs artifacts.
The tag workflow publishes `ai.loomspan:loomspan-spring-boot-starter` using
`CENTRAL_TOKEN_USERNAME`, `CENTRAL_TOKEN_PASSWORD`, `GPG_PRIVATE_KEY` and
`GPG_PASSPHRASE`. The Sonatype namespace must cover `ai.loomspan`, and the signing
public key must meet the publishing service's current requirements. The current
plugin enables automatic publication and waits for **validation**, with a
30-minute maximum wait. A successful upload job does not establish that publication
or search indexing has completed: confirm the deployment in the Central Portal.

If Maven upload fails, inspect the Central Portal before retrying because a
deployment may already exist. Retry through the original tag run after resolving
the failure. Published Maven versions cannot be overwritten.

Cloud owns Console versions, the Console skill marker, native distribution, and
evaluation fixture hashes. Its release metadata lists the tested Framework
version so users can choose a Console download. The package ships its matching
skill. The [Console setup guide](../console-setup.md) covers exact separate
installation and the Java target connection.
[Cloud packaging instructions](https://github.com/loomspan/loomspan-cloud/tree/main/platform/release)

## Begin the next development cycle

From a clean worktree, update, review, commit and push the next snapshot:

```bash
python scripts/loomspan_version.py set <next-version>-SNAPSHOT
```

The release tag continues to identify the released commit. Framework guidance
resolves releases from exact Framework tags and snapshots from `main` only when
the root version matches. Pin the source commit for reproducible snapshot
evaluations.
