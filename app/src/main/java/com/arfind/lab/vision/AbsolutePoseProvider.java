package com.arfind.lab.vision;
import com.arfind.lab.core.Transform;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
/** 实时绝对位姿发布器。 */
public final class AbsolutePoseProvider {
 public static final int SOURCE_VISUAL=1,SOURCE_CLOUD=2,SOURCE_EXTERNAL=4;
 public record Snapshot(long timestampNs,Transform mapFromCamera,double[] covariance6x6,int sourceMask,double confidence,long referenceVersion,double innovation,String status) {}
 private final CopyOnWriteArrayList<Consumer<Snapshot>> listeners=new CopyOnWriteArrayList<>(); private volatile Snapshot latest; private Transform lastArPose; private long referenceVersion;
 public void subscribe(Consumer<Snapshot> l){listeners.add(l);if(latest!=null)l.accept(latest);} public void unsubscribe(Consumer<Snapshot> l){listeners.remove(l);} public Snapshot latest(){return latest;} public Snapshot snapshot(){return latest;} public Snapshot at(long t){return latest!=null&&latest.timestampNs<=t?latest:null;}
 public synchronized void publish(Snapshot v){latest=v;for(Consumer<Snapshot> l:listeners)l.accept(v);}
 public synchronized void submitAbsolute(long t,Transform p,double[] c,int s,double i){if(c==null||c.length!=36)throw new IllegalArgumentException("协方差需要 6×6 矩阵");publish(new Snapshot(t,p,c,s,1,referenceVersion,i,"absolute"));}
 public synchronized void submitArRelative(long t,Transform p){if(lastArPose!=null&&latest!=null)publish(new Snapshot(t,latest.mapFromCamera.times(lastArPose.inverse().times(p)),latest.covariance6x6,latest.sourceMask,latest.confidence,referenceVersion,latest.innovation,"propagated"));lastArPose=p;}
 public synchronized void resetArReference(Transform p){referenceVersion++;lastArPose=p;if(latest!=null)publish(new Snapshot(latest.timestampNs,latest.mapFromCamera,latest.covariance6x6,latest.sourceMask,latest.confidence,referenceVersion,latest.innovation,"reference_reset"));}
}
