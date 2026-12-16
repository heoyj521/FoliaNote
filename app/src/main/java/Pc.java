package dev.folianote.reader;
import com.itextpdf.text.pdf.*;
import com.itextpdf.text.Rectangle;
import java.util.ArrayList;
final class Pc {
    static class Item {
        int page,color;
        String text;
        float width; int alpha;
        boolean high;
        float[] points;
    }
    static float[] values(PdfArray a){
        if(a==null)return new float[0];
        float[] v=new float[a.size()];
        for(int i=0;i<v.length;i++)v[i]=a.getAsNumber(i).floatValue();
        return v;
    }
    static void convert(float[] q,float left,float bottom,float w,float h,int rot,boolean toPdf,int start){
        for(int j=start;j+1<q.length;j+=2){
            float a=q[j],b=q[j+1];
            if(toPdf){
                a*=w;b*=h;
                q[j]=left+(rot==0?a:rot==90?b:rot==180?w-a:h-b);
                q[j+1]=bottom+(rot==0?h-b:rot==90?a:rot==180?b:w-a);
            }else{
                a-=left;b-=bottom;
                q[j]=(rot==0?a:rot==90?b:rot==180?w-a:w-b)/w;
                q[j+1]=(rot==0?h-b:rot==90?a:rot==180?b:h-a)/h;
            }
        }
    }
    static boolean repair(float[] q,float left,float bottom,float w,float h,int rot){
        if(q.length<10||q.length%2!=0||Math.hypot(q[6]-q[8],q[7]-q[9])<60)return false;
        float[] copy=q.clone();
        for(int i=8;i<copy.length;i+=2){copy[i]/=w;copy[i+1]/=h;}
        convert(copy,left,bottom,w,h,rot,true,8);
        if(Math.hypot(copy[6]-copy[8],copy[7]-copy[9])>3)return false;
        for(int i=10;i<copy.length;i+=2)if(Math.hypot(copy[i]-copy[i-2],copy[i+1]-copy[i-1])>35)return false;
        System.arraycopy(copy,8,q,8,q.length-8);return true;
    }
    static int rgb(float[] c,int fallback){
        if(c.length==1)c=new float[]{c[0],c[0],c[0]};
        if(c.length!=3)return fallback;
        return 0xff000000|Math.round(c[0]*255)<<16|Math.round(c[1]*255)<<8|Math.round(c[2]*255);
    }
    int opacity; final ArrayList<Item> items=new ArrayList<>();
    int fixes;
    void add(float[] pts,int page,int color,float width,boolean high,String text){
        Item m=new Item();m.alpha=opacity;m.points=pts;m.color=color;m.width=width;m.page=page;m.high=high;m.text=text;items.add(m);
    }
    Pc(java.io.File f)throws Exception{
        PdfReader r=new PdfReader(f.getAbsolutePath());
        try{
            for(int n=1;n<=r.getNumberOfPages();n++){
                PdfArray list=r.getPageN(n).getAsArray(PdfName.ANNOTS);
                if(list==null)continue;
                Rectangle box=r.getCropBox(n);int rot=r.getPageRotation(n);
                float w=rot%180==0?box.getWidth():box.getHeight(),h=rot%180==0?box.getHeight():box.getWidth();
                for(int j=0;j<list.size();j++)try{
                    PdfDictionary d=list.getAsDict(j);
                    String kind=String.valueOf(d.getAsName(PdfName.SUBTYPE));
                    if(kind.equals("/Popup")||kind.equals("/Link")||kind.equals("/Widget"))continue;
                    PdfNumber flags=d.getAsNumber(PdfName.F);
                    if(flags!=null&&(flags.intValue()&34)!=0)continue;
                    boolean high=kind.equals("/Highlight");
                    PdfNumber ca=d.getAsNumber(new PdfName("CA"));opacity=ca==null?(high?92:255):Math.max(0,Math.min(255,Math.round(255*ca.floatValue())));int color=rgb(values(d.getAsArray(PdfName.C)),high?0xffffce20:0xff325fc2);
                    PdfDictionary bs=d.getAsDict(PdfName.BS);
                    float width=bs==null||bs.getAsNumber(PdfName.W)==null?1.5f:bs.getAsNumber(PdfName.W).floatValue()*600/w;
                    PdfArray paths=d.getAsArray(PdfName.INKLIST);
                    if(paths!=null)for(int k=0;k<paths.size();k++){
                        float[] q=values(paths.getAsArray(k));if(q.length<4||q.length%2!=0)continue;
                        if(repair(q,box.getLeft(),box.getBottom(),w,h,rot))fixes++;
                        convert(q,box.getLeft(),box.getBottom(),w,h,rot,false,0);add(q,n-1,color,width,false,null);
                    }
                    if(high||kind.equals("/Underline")||kind.equals("/StrikeOut")||kind.equals("/Squiggly")){
                        float[] q=values(d.getAsArray(PdfName.QUADPOINTS));
                        convert(q,box.getLeft(),box.getBottom(),w,h,rot,false,0);
                        for(int k=0;k+7<q.length;k+=8){
                            float x=1,y=1,right=0,bottom=0;
                            for(int i=k;i<k+8;i+=2){x=Math.min(x,q[i]);y=Math.min(y,q[i+1]);right=Math.max(right,q[i]);bottom=Math.max(bottom,q[i+1]);}
                            float at=high||kind.equals("/StrikeOut")?(y+bottom)/2:bottom;
                            add(new float[]{x,at,right,at},n-1,color,high?(bottom-y)*h*600/w:width,high,null);
                        }
                    }
                    PdfString msg=d.getAsString(PdfName.CONTENTS);float[] rect=values(d.getAsArray(PdfName.RECT));
                    if(msg!=null&&rect.length==4&&!msg.toUnicodeString().trim().isEmpty()){
                        convert(rect,box.getLeft(),box.getBottom(),w,h,rot,false,0);
                        add(new float[]{Math.min(.98f,Math.max(.02f,Math.min(rect[0],rect[2])+.01f)),Math.min(.98f,Math.max(.02f,Math.min(rect[1],rect[3])+.01f))},n-1,color,1,false,msg.toUnicodeString());
                    }
                }catch(RuntimeException invalid){}
            }
        }finally{r.close();}
    }
}

