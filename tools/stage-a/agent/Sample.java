package timing;
import java.util.*;
import java.io.*;
public class Sample {
 static final Map<String,Integer> calls=new TreeMap<>();
 public static synchronized void call(String site){calls.merge(site,1,Integer::sum);}
 static long[] start=new long[32];static long[][] records=new long[20][250000];
 static int[] sizes=new int[32];static int tick;
 public static void begin(int id){if(id==0)tick++;start[id]=System.nanoTime();}
 public static void end(int id){long t=System.nanoTime()-start[id];int i=sizes[id]++; if(i<records[id].length)records[id][i]=((long)tick<<40)|t;}
 public static void init(List<String> labels){
  Runtime.getRuntime().addShutdownHook(new Thread(()->{
   try(var w=new PrintWriter(System.getProperty("audit.out"))){
    try(var out=new PrintWriter(System.getProperty("audit.out")+".calls")){
     calls.forEach((site,count)->out.println(site+" "+count));
    }
    w.println("method,tick,ns");
    for(int id=0;id<labels.size();id++){
     for(int i=0;i<Math.min(sizes[id],records[id].length);i++){
      long k=records[id][i];w.println(labels.get(id)+","+(k>>>40)+","+(k&((1L<<40)-1)));
     }
     System.err.println("TICKPROBE "+labels.get(id)+" "+sizes[id]);
    }
   }catch(Exception e){e.printStackTrace();}
  },"audit-dump"));
 }
}
