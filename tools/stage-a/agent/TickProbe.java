import java.lang.instrument.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
public class TickProbe {
 public static void premain(String arg,Instrumentation inst)throws Exception {
  inst.appendToBootstrapClassLoaderSearch(new JarFile(arg));
  var names=List.of("MinecraftAiCoreClient.connectedTick","SurvivalGuard.tickLocked","UniversalGoalExecution.scanOreChunks","UniversalGoalExecution.findNearestGatherBlock","FoodSurvivalCoordinator.tick","MinecraftAiCoreClient.tickUniversalGoal","ClientWorldProtection.inspectHarvestTarget","NavFlightRecorder.recordTick","WorldKnowledgeStore.saveIfDirty","MinecraftAiCoreClient.onTick","MinecraftAiCoreClient.tickExternalTask","UniversalGoalExecution.tickGather","Minecraft.runTick","BehaviorFlight.sample","ObservedWorld.snapshot","ObservedWorld.cells","BehaviorFlight.record");
  var root="dev/mcaicore/";
  timing.Sample.init(names);
  inst.addTransformer(new ClassFileTransformer(){
   public byte[] transform(ClassLoader loader,String cls,Class<?> old,ProtectionDomain pd,byte[] buf){
    if(cls==null || !(cls.startsWith(root)||cls.equals("net/minecraft/client/Minecraft"))) return null;
    String simple=cls.substring(cls.lastIndexOf('/')+1);
    boolean actions=Set.of("C4FabricExecution","UniversalGoalExecution","FoodSurvivalExecutor",
        "ClientCraftingExecutor","ClientSmeltingExecutor","MeleeExecutor","FabricWorldPort","FabricBaritonePort").contains(simple);
    if(!actions && names.stream().noneMatch(n->n.startsWith(simple+"."))) return null;
    var r=new ClassReader(buf);var w=new ClassWriter(r,ClassWriter.COMPUTE_MAXS);
    r.accept(new ClassVisitor(Opcodes.ASM9,w){
     public MethodVisitor visitMethod(int a,String n,String d,String sig,String[] ex){
      MethodVisitor m=super.visitMethod(a,n,d,sig,ex);
      if(actions)m=new MethodVisitor(Opcodes.ASM9,m){
       public void visitMethodInsn(int opcode,String owner,String method,String desc,boolean itf) {
        if(Set.of("clickBlock","onPlayerDamageBlock","resetBlockRemoving","setSelectedSlot","setYRot","setXRot","setDown","useItemOn","useItem","handleContainerInput","closeContainer","attack","swing","lookAt","setGoalAndPath","mine","cancelEverything","forceCancel","clearAllKeys","onLostControl","cancel","releaseUsingItem","setInputForceState","stopDestroyBlock","setPaused","hold","release").contains(method)
         && (!method.equals("cancel") || owner.endsWith("IMineProcess"))
         && !owner.equals(root+"Flight")) {
         mv.visitLdcInsn(simple+"."+method);
         mv.visitMethodInsn(Opcodes.INVOKESTATIC,"timing/Sample","call","(Ljava/lang/String;)V",false);
        }
        super.visitMethodInsn(opcode,owner,method,desc,itf);
       }
      };
      int i=names.indexOf(simple+"."+n); if(i<0)return m;
      return new MethodVisitor(Opcodes.ASM9,m){
       void mark(String tag){mv.visitLdcInsn(i);mv.visitMethodInsn(Opcodes.INVOKESTATIC,"timing/Sample",tag,"(I)V",false);}
       public void visitCode(){super.visitCode();mark("begin");}
       public void visitInsn(int op){if(op>=172 && op<=177)mark("end");super.visitInsn(op);}
      };
     }
    },0);return w.toByteArray();
   }
  });
 }
}
