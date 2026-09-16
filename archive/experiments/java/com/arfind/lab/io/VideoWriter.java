package com.arfind.lab.io;

import android.media.*;
import android.media.Image;
import com.arfind.lab.core.Observation;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.List;

/** 将带采集时间戳的灰度观测编码为 AVC 视频，便于复查实际输入。 */
public final class VideoWriter {
    private VideoWriter() {}
    public static void write(File file,List<Observation> observations) throws IOException {
        if(observations.isEmpty()) return;
        Observation first=observations.get(0);
        MediaFormat format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,first.width,first.height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE,2_000_000); format.setInteger(MediaFormat.KEY_FRAME_RATE,10); format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
        MediaCodec codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaMuxer muxer=null; boolean codecStarted=false,muxerStarted=false; int track=-1;
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start(); codecStarted=true;
            muxer=new MediaMuxer(file.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo(); int index=0; boolean eos=false,done=false;
            long deadline=android.os.SystemClock.elapsedRealtime()+30_000;
            while(!done) {
                if(android.os.SystemClock.elapsedRealtime()>deadline) throw new IOException("视频编码超时");
                if(!eos) {
                    int input=codec.dequeueInputBuffer(10_000);
                    if(input>=0) {
                        long timestamp=index<observations.size()?(observations.get(index).timestampNs-first.timestampNs)/1000:3_000_000;
                        if(index==observations.size()) { codec.queueInputBuffer(input,0,0,timestamp,MediaCodec.BUFFER_FLAG_END_OF_STREAM); eos=true; }
                        else {
                            Image image=codec.getInputImage(input); if(image==null) throw new IOException("编码器未提供 YUV 图像缓冲区");
                            Observation observation=observations.get(index++);
                            if(observation.width!=first.width||observation.height!=first.height) throw new IOException("窗口内图像尺寸改变");
                            for(int p=0;p<3;p++) {
                                Image.Plane plane=image.getPlanes()[p]; ByteBuffer data=plane.getBuffer(); int offset=data.position();
                                int w=p==0?first.width:first.width/2,h=p==0?first.height:first.height/2;
                                for(int y=0;y<h;y++) for(int x=0;x<w;x++) data.put(offset+y*plane.getRowStride()+x*plane.getPixelStride(),p==0?observation.gray[y*w+x]:(byte)128);
                            }
                            codec.queueInputBuffer(input,0,first.width*first.height*3/2,timestamp,0);
                        }
                    }
                }
                int output=codec.dequeueOutputBuffer(info,10_000);
                if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track=muxer.addTrack(codec.getOutputFormat()); muxer.start(); muxerStarted=true; }
                else if(output>=0) {
                    ByteBuffer encoded=codec.getOutputBuffer(output);
                    if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0) info.size=0;
                    if(info.size>0) {
                        if(!muxerStarted||encoded==null) throw new IOException("视频轨道初始化失败");
                        encoded.position(info.offset); encoded.limit(info.offset+info.size); muxer.writeSampleData(track,encoded,info);
                    }
                    done=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0; codec.releaseOutputBuffer(output,false);
                }
            }
        } finally {
            if(codecStarted) codec.stop(); codec.release();
            if(muxer!=null) { try { if(muxerStarted) muxer.stop(); } finally { muxer.release(); } }
        }
    }
}
