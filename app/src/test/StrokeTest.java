package dev.folianote.reader;
class StrokeTest{
 public static void main(String[] args)throws Exception{
 int hits=0;
 for(int i=1;i<=8;i++)if(StrokeMath.touches(50,0,50,100,10,10*i,90,10*i,1))hits++;
 assert hits==8;
 assert !StrokeMath.touches(0,0,0,100,10,50,90,50,8);
 assert StrokeMath.touches(30,45,30,45,10,50,90,50,8);
 assert StrokeMath.touches(5,5,5,5,5,5,5,5,1);
 assert !StrokeMath.touches(1,1,40,40,1,20,40,59,5);
 assert StrokeMath.tint(0xffbbdbe3,255)==0xffbbdbe3;
 assert StrokeMath.tint(0xff9ad5bb,92)==0xffdbf0e6;
 Pc pc=new Pc(new java.io.File(args[0]));
 int n=0;
 for(Pc.Item m:pc.items)if(m.high){
 int t=StrokeMath.tint(m.color,m.alpha);
 if(m.alpha==255)assert t==m.color;
 assert StrokeMath.tint(m.color,0)==0xffffffff;
 for(int shift=0;shift<=16;shift+=8){
     int source=(m.color>>>shift)&255;
     int expected=Math.round(255+(source-255)*(m.alpha/255f));
     assert ((t>>>shift)&255)==expected;
 }
 n++;System.out.printf("opacity %d, paper #%06x%n",m.alpha,t&0xffffff);
 }
 assert n>0;
 System.out.println("OK");
 }}
