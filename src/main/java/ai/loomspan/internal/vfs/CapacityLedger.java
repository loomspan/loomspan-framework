package ai.loomspan.internal.vfs;
import java.io.IOException;
/** Backend-local accounting. No filesystem work occurs under this lock. */
final class CapacityLedger {
 static final class Balance { long bytes, slots; }
 static final class Receipt {
  final Balance session; long bytes; boolean released;
  Receipt(Balance session) { this.session=session; }
 }
 private final long resourceLimit, sessionLimit, engineLimit, slotLimit;
 private long bytes;
 CapacityLedger(long resource,long session,long engine,long slots) {
  if(resource<0 || session<0 || engine<0 || slots<0) throw new IllegalArgumentException("Negative capacity");
  resourceLimit=resource;sessionLimit=session;engineLimit=engine;slotLimit=slots;
 }
 synchronized Receipt claim(Balance session) throws IOException {
  check(session.slots,1,slotLimit,"max-resources-per-session");session.slots++;return new Receipt(session);
 }
 synchronized void reserve(Receipt r,long amount) throws IOException {
  if(r.released) throw new IOException("Released resource");
  if(amount<0) throw new IllegalArgumentException("Negative reservation");
  check(r.bytes,amount,resourceLimit,"max-resource-size");
  check(r.session.bytes,amount,sessionLimit,"max-session-size");
  check(bytes,amount,engineLimit,"max-engine-size");
  r.bytes+=amount;r.session.bytes+=amount;bytes+=amount;
 }
 synchronized void reconcile(Receipt r,long retained) {
  if(r.released || retained<0 || retained>r.bytes) return;
  long reclaimed=r.bytes-retained;r.bytes=retained;r.session.bytes-=reclaimed;bytes-=reclaimed;
 }
 synchronized void release(Receipt r) {
  if(r.released)return;reconcile(r,0);r.session.slots--;r.released=true;
 }
 private static void check(long used,long amount,long limit,String name) throws IOException {
  if(amount>Long.MAX_VALUE-used || (limit>0 && amount>limit-used))
   throw new IOException("loomspan.resources."+name+" exceeded (configured value "+limit+")");
 }
}
