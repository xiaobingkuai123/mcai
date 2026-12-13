package cn.xiaobingkuai123.mcai;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class MenuActionGateTest {
 @Test void informationDoesNotConsumeInventoryLifetimeAndConfirmationRunsOnce() {
  var gate=new MenuActionGate();var current=new AtomicBoolean(true);var calls=new AtomicInteger();var sounds=new AtomicInteger();
  assertFalse(gate.invoke("information",null,false,current::get,sounds::incrementAndGet));
  assertEquals(0,sounds.get());
  assertTrue(gate.invoke("continue",calls::incrementAndGet,false,current::get,sounds::incrementAndGet));
  assertTrue(gate.invoke("back",calls::incrementAndGet,false,current::get,sounds::incrementAndGet));
  assertTrue(gate.invoke("confirm",calls::incrementAndGet,true,current::get,sounds::incrementAndGet));
  assertFalse(gate.invoke("confirm",calls::incrementAndGet,true,current::get,sounds::incrementAndGet));
  assertEquals(3,calls.get());assertEquals(3,sounds.get());
  current.set(false);assertFalse(gate.invoke("back",calls::incrementAndGet,false,current::get,sounds::incrementAndGet));
 }
 @Test void rejectedActionCanBeRetriedAndBedrockResultIsConsumedOnce() {
  var gate=new MenuActionGate();var token=new AtomicBoolean(false);var calls=new AtomicInteger();
  assertFalse(gate.invoke("confirm",calls::incrementAndGet,true,token::get,()->{}));
  token.set(true);assertTrue(gate.invoke("confirm",calls::incrementAndGet,true,()->token.compareAndSet(true,false),()->{}));
  assertFalse(gate.invoke("back",calls::incrementAndGet,false,()->token.compareAndSet(true,false),()->{}));
  assertEquals(1,calls.get());
 }
}
