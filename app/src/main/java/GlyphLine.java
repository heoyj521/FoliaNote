package dev.folianote.reader;
import java.util.*;
final class GlyphLine { String error;
    static final class Glyph {
        final float x,end,y,h;
        Glyph(float x,float y,float w,float h){this.x=x;this.end=x+w;this.y=y;this.h=h;}
    }
    final ArrayList<Glyph> all=new ArrayList<>();
    final float width,height;
    GlyphLine(float w,float h){width=w;height=h;}
    void add(float x,float y,float w,float h){
        if(lines!=null){lines=null;byGlyph.clear();}
        if(w>0&&h>0&&x>=0&&y>=0&&x<width&&y<=height)all.add(new Glyph(x,y,w,h));
    }
    // Use the touched baseline and stop at a column gutter.
    Glyph[] hit(float x,float y){
        Glyph anchor=null;
        float best=Float.MAX_VALUE;
        for(Glyph g:all){
            if(x<g.x||x>g.end||y<g.y-g.h||y>g.y+.23f*g.h)continue;
            float d=Math.abs(y-g.y+.45f*g.h);
            if(d<best){anchor=g;best=d;}
        }
        if(anchor==null)return null;
        arrange();
        return byGlyph.get(anchor);
    }
    static float[] span(Glyph[] row,float from,float to){
        float lo=Math.min(from,to),hi=Math.max(from,to),a=Float.MAX_VALUE,b=-1;
        for(Glyph g:row)if(g.end>=lo&&g.x<=hi){a=Math.min(a,g.x);b=Math.max(b,g.end);}
        return new float[]{a,b};
    }
    static final class Row {
        final Glyph[] letters;
        final float left,right,base,size;
        Row(Glyph[] chars){
            letters=chars;left=chars[0].x;right=chars[chars.length-1].end;
            Glyph mid=chars[chars.length/2];base=mid.y;size=mid.h;
        }
        float center(){return base-.4f*size;}
        float snapX(float x){
            float best=Float.MAX_VALUE,v=x;
            for(Glyph g:letters){
                if(g.x<=x&&g.end>=x)return x;
                float close=x<g.x?g.x:g.end;
                if(Math.abs(x-close)<best){v=close;best=Math.abs(x-close);}
            }
            return v;
        }
    }
    private ArrayList<Row> lines;
    private final IdentityHashMap<Glyph,Glyph[]> byGlyph=new IdentityHashMap<>();
    // Keep original touch boxes, but align small raised/lowered runs to their host baseline.
    private ArrayList<Glyph> align(IdentityHashMap<Glyph,Glyph> originals){
        ArrayList<Glyph> sorted=new ArrayList<>(all);
        sorted.sort((a,b)->Float.compare(a.y,b.y));
        ArrayList<Glyph> result=new ArrayList<>(sorted.size());
        ArrayList<Glyph[]> runs=new ArrayList<>();
        for(int i=0;i<sorted.size();){
            int start=i++;Glyph g=sorted.get(start);
            while(i<sorted.size()&&sorted.get(i).y-g.y<.24f*g.h)i++;
            Glyph[] band=sorted.subList(start,i).toArray(new Glyph[0]);
            Arrays.sort(band,(a,b)->Float.compare(a.x,b.x));
            int begin=0;
            for(int k=1;k<=band.length;k++){
                if(k==band.length||band[k].x-band[k-1].end>1.55f*Math.max(band[k-1].h,band[k].h)){
                    runs.add(Arrays.copyOfRange(band,begin,k));begin=k;
                }
            }
        }
        for(Glyph[] run:runs){
            Glyph mid=run[run.length/2],host=null;
            float best=Float.MAX_VALUE;
            if(run.length<=8)for(Glyph[] other:runs){
                if(other==run||other.length<2)continue;
                Glyph normal=other[other.length/2];
                float delta=normal.y-mid.y;
                if(delta>normal.h*.88f||delta< -normal.h*.6f||Math.abs(delta)<normal.h*.18f)continue;
                if(mid.h>normal.h*1.18f||other.length<=run.length&&mid.h>=normal.h*.9f)continue;
                float gap=Math.max(other[0].x-run[run.length-1].end,run[0].x-other[other.length-1].end);
                if(gap<-.35f*normal.h){
                    float nearest=Float.MAX_VALUE;
                    boolean collides=false;
                    for(Glyph letter:other){
                        float space=Math.max(letter.x-run[run.length-1].end,run[0].x-letter.end);
                        if(space<-.35f*normal.h){collides=true;break;}
                        nearest=Math.min(nearest,Math.abs(space));
                    }
                    if(collides)continue;
                    gap=nearest;
                }
                if(gap>1.1f*normal.h)continue;
                float cost=(Math.abs(gap)+Math.abs(delta)*.5f)/normal.h;
                if(cost<best){host=normal;best=cost;}
            }
            for(Glyph g:run){
                Glyph placed=host==null?g:new Glyph(g.x,host.y,g.end-g.x,host.h);
                originals.put(placed,g);result.add(placed);
            }
        }
        return result;
    }
    private void arrange(){
        if(lines!=null)return;
        lines=new ArrayList<>();
        IdentityHashMap<Glyph,Glyph> originals=new IdentityHashMap<>();
        ArrayList<Glyph> sorted=align(originals);
        sorted.sort((a,b)->Float.compare(a.y,b.y));
        for(int i=0;i<sorted.size();){
            int first=i++;
            Glyph start=sorted.get(first);
            while(i<sorted.size()&&sorted.get(i).y-start.y<.36f*start.h)i++;
            Glyph[] row=sorted.subList(first,i).toArray(new Glyph[0]);
            Arrays.sort(row,(a,b)->Float.compare(a.x,b.x));
            int from=0;
            for(int j=1;j<=row.length;j++){
                if(j==row.length||row[j].x-row[j-1].end>1.35f*Math.max(row[j-1].h,row[j].h)){
                    Glyph[] group=Arrays.copyOfRange(row,from,j);
                    lines.add(new Row(group));for(Glyph c:group)byGlyph.put(originals.get(c),group);from=j;
                }
            }
        }
    }
    static class Range {
        final ArrayList<Row> rows=new ArrayList<>();
        int first;
        float start;
        ArrayList<float[]> select(float x,float y){
            int last=first;
            float dist=Math.abs(y-rows.get(first).center());
            for(int i=0;i<rows.size();i++){
                float d=Math.abs(y-rows.get(i).center());
                if(d<dist){last=i;dist=d;}
            }
            ArrayList<float[]> result=new ArrayList<>();
            int top=Math.min(first,last),bottom=Math.max(first,last);
            float end=rows.get(last).snapX(x);
            for(int i=top;i<=bottom;i++){
                Row r=rows.get(i);
                float a=i==first?start:r.left,b=i==last?end:r.right;
                if(first>last){a=i==last?end:r.left;b=i==first?start:r.right;}
                float[] s=span(r.letters,a,b);
                if(s[1]>s[0])result.add(new float[]{s[0],s[1],r.base,r.size});
            }
            return result;
        }
    }
    Range range(Glyph[] touched,float x){
        arrange();
        Row anchor=new Row(touched);
        Range range=new Range();range.start=x;range.rows.add(anchor);
        // Follow a contiguous column. Short final lines keep the preceding column bounds.
        for(int dir:new int[]{-1,1}){
            Row prev=anchor;
            float left=anchor.left,right=anchor.right;
            for(int k=0;k<lines.size();k++){
                Row r=lines.get(dir==1?k:lines.size()-1-k);
                float gap=(r.base-prev.base)*dir;
                if(gap<.65f*anchor.size)continue;
                if(gap>3.2f*Math.max(anchor.size,prev.size))break;
                if(r.size<anchor.size*.56f||r.size>anchor.size*1.6f)continue;
                float shared=Math.min(right,r.right)-Math.max(left,r.left);
                if(shared<=0||shared<.3f*Math.min(right-left,r.right-r.left))continue;
                if(right-left>width*.25f && r.right-r.left>1.65f*(right-left))continue;
                if(dir==1)range.rows.add(r);else range.rows.add(0,r);
                if(r.right-r.left>right-left){left=r.left;right=r.right;}
                prev=r;
            }
        }
        range.first=range.rows.indexOf(anchor);
        return range;
    }

}


