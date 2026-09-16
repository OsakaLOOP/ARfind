package com.arfind.lab.spatial;

import android.media.Image;
import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import com.google.ar.core.*;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import java.nio.ByteBuffer;

public final class FrameCapture {
    private FrameCapture() {}
    public static Transform pose(Pose p) { return Transform.from(p.getTranslation(),p.getRotationQuaternion()); }
    public static Observation copy(Frame frame) throws Exception {
        try(Image image=frame.acquireCameraImage()) {
            int w=image.getWidth(),h=image.getHeight();
            Image.Plane plane=image.getPlanes()[0]; ByteBuffer buffer=plane.getBuffer(); int base=buffer.position();
            byte[] gray=new byte[w*h];
            for(int y=0;y<h;y++) for(int x=0;x<w;x++) gray[y*w+x]=buffer.get(base+y*plane.getRowStride()+x*plane.getPixelStride());
            double scale=Math.min(1,640.0/Math.max(w,h));
            int width=Math.max(8,(int)Math.round(w*scale/8)*8),height=Math.max(8,(int)Math.round(h*scale/8)*8);
            Mat source=new Mat(h,w,CvType.CV_8UC1),target=new Mat(); byte[] resized=new byte[width*height];
            try { source.put(0,0,gray); Imgproc.resize(source,target,new Size(width,height),0,0,Imgproc.INTER_AREA); target.get(0,0,resized); }
            finally { source.release(); target.release(); }
            CameraIntrinsics intrinsics=frame.getCamera().getImageIntrinsics();
            float[] focal=intrinsics.getFocalLength(),center=intrinsics.getPrincipalPoint(); int[] dimensions=intrinsics.getImageDimensions();
            if(dimensions[0]!=w||dimensions[1]!=h) throw new IllegalStateException("相机图像与内参尺寸不一致");
            double sx=(double)width/w,sy=(double)height/h;
            if(Math.abs(image.getTimestamp()-frame.getTimestamp())>5_000_000L) throw new IllegalStateException("相机图像与位姿时间戳不一致");
            return new Observation(frame.getTimestamp(),width,height,resized,focal[0]*sx,focal[1]*sy,(center[0]+0.5)*sx-0.5,(center[1]+0.5)*sy-0.5,pose(frame.getCamera().getPose()));
        }
    }
}
