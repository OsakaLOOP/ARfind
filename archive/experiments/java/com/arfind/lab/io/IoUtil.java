package com.arfind.lab.io;
import java.io.*;
public final class IoUtil {
    private IoUtil() {}
    public static byte[] readAll(InputStream input) throws IOException { ByteArrayOutputStream output=new ByteArrayOutputStream(); copy(input,output); return output.toByteArray(); }
    public static long copy(InputStream input,OutputStream output) throws IOException { byte[] buffer=new byte[16*1024]; long total=0; int count; while((count=input.read(buffer))!=-1){ output.write(buffer,0,count); total+=count; } return total; }
}
