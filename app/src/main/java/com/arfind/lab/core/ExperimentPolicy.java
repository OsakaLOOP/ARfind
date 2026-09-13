package com.arfind.lab.core;

public final class ExperimentPolicy {
    public static final long WINDOW_NS = 3_000_000_000L;
    public static final long MIN_GAP_MS = 60_000L;
    public static final int MAX_KEYFRAMES = 40;
    public static final int MAX_QUERY_FRAMES = 6;
    private ExperimentPolicy() {}
    public static boolean windowEnded(long startNs,long nowNs) { return nowNs-startNs>=WINDOW_NS; }
    public static long gapMs(long referenceWall,long referenceElapsed,int referenceBoot,
                             long nowWall,long nowElapsed,int nowBoot) {
        return referenceBoot==nowBoot ? nowElapsed-referenceElapsed : nowWall-referenceWall;
    }
    public static boolean recallAllowed(long gapMs) { return gapMs>MIN_GAP_MS; }
}
