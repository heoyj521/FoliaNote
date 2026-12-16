package dev.folianote.reader;
class CheckPc{
 public static void main(String[] args)throws Exception{
 for(String f:args){
 Pc p=new Pc(new java.io.File(f));int ink=0,points=0,high=0,note=0;
 for(Pc.Item m:p.items){
 if(m.text!=null)note++;
 else if(m.high)high++;
 else {ink++;points+=m.points.length/2;for(int i=2;i<m.points.length;i+=2)assert Math.abs(m.points[i+1]-m.points[i-1])<.01;}
 }
 System.out.println(p.fixes+" repairs "+ink+" strokes "+points+" pts "+high+" highlight rows "+note+" comments");
 assert ink==3&&points==703&&high>0&&note>0;
 }
 }
}
