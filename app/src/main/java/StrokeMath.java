package dev.folianote.reader;
final class StrokeMath {
    static int channel(int color,int opacity){return 255-((255-color)*opacity+127)/255;}
    static int tint(int rgb,int opacity){
        return 0xff000000|(channel(rgb>>16&255,opacity)<<16)|(channel(rgb>>8&255,opacity)<<8)|channel(rgb&255,opacity);
    }
    static double distance(float x,float y,float ax,float ay,float bx,float by){
        float vx=bx-ax,vy=by-ay;
        float t=Math.max(0,Math.min(1,((x-ax)*vx+(y-ay)*vy)/Math.max(.000001f,vx*vx+vy*vy)));
        return Math.hypot(x-ax-t*vx,y-ay-t*vy);
    }
    static boolean touches(float x,float y,float u,float v,float a,float b,float c,float d,float radius){
        if(Math.max(a,c)+radius<Math.min(x,u)||Math.max(x,u)+radius<Math.min(a,c)||
           Math.max(b,d)+radius<Math.min(y,v)||Math.max(y,v)+radius<Math.min(b,d))return false;
        float dx=u-x,dy=v-y,ex=c-a,ey=d-b;
        float det=dx*ey-dy*ex;
        if(det!=0){
            float t=((a-x)*ey-(b-y)*ex)/det,s=((a-x)*dy-(b-y)*dx)/det;
            if(t>=0&&t<=1&&s>=0&&s<=1)return true;
        }
        return distance(x,y,a,b,c,d)<=radius||distance(u,v,a,b,c,d)<=radius||
               distance(a,b,x,y,u,v)<=radius||distance(c,d,x,y,u,v)<=radius;
    }
}
