package dev.folianote.reader;
import java.util.*;
import com.itextpdf.text.pdf.PdfReader;
class MultiTest {
 static GlyphLine.Glyph nearest(GlyphLine d,float x,float y){
    GlyphLine.Glyph best=null;double dist=999;
    for(GlyphLine.Glyph g:d.all){double v=Math.hypot((g.x+g.end)/2-x,g.y-y);if(v<dist){dist=v;best=g;}}
    return best;
 }
 static ArrayList<float[]> sweep(GlyphLine d,GlyphLine.Glyph a,GlyphLine.Glyph b){
    float x=(a.x+a.end)/2,y=a.y-a.h*.4f;
    return d.range(d.hit(x,y),x).select((b.x+b.end)/2,b.y-b.h*.4f);
 }
 public static void main(String[] args)throws Exception{
    PdfReader r=new PdfReader(new java.io.FileInputStream(args[0]));
    GlyphLine d=new TextMap(r,2).line;
    for(int offset:new int[]{0,246}){
        GlyphLine.Glyph a=nearest(d,180+offset,90.8f),b=nearest(d,125+offset,138.6f);
        ArrayList<float[]> down=sweep(d,a,b),up=sweep(d,b,a);
        System.out.println(down.size()+" / "+up.size());
        assert down.size()==5 && up.size()==5;
        for(int i=0;i<5;i++){
            float[] v=down.get(i);System.out.println(Arrays.toString(v));
            assert Arrays.equals(v,up.get(i));
            assert offset==0?v[1]<300:v[0]>300;
            if(i>0&&i<4)assert v[1]-v[0]>210;
        }
        assert down.get(0)[0]==a.x&&down.get(4)[1]==b.end;
        assert sweep(d,a,nearest(d,200+offset,90.8f)).size()==1;
    }
    r.close();System.out.println("OK");
 }
}
