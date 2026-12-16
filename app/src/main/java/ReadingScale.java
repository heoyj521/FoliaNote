package dev.folianote.reader;
final class ReadingScale {
    static float clamp(boolean continuous,float z){return Math.max(.40f,Math.min(5f,z));}
    static boolean swipe(float z){return z<=1.08001f;}
    static float turn(boolean continuous,float z){return continuous?Math.min(1f,z):swipe(z)?z:1f;}
}
