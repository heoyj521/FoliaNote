package dev.folianote.reader;
import com.itextpdf.text.pdf.PdfReader;
class Check {
 public static void main(String[] args)throws Exception{
 PdfReader p=new PdfReader(new java.io.FileInputStream(args[0]));
 for(int i=1;i<=p.getNumberOfPages();i++){
 GlyphLine l=new TextMap(p,i).line;
 int hits=0;
 for(GlyphLine.Glyph g:l.all){
 GlyphLine.Glyph[] r=l.hit((g.x+g.end)/2,g.y-g.h*.4f);
 if(r!=null&&GlyphLine.span(r,g.x+.01f,g.end)[1]>=g.end)hits++;
 }
 System.out.println(i+" "+l.all.size()+" "+hits);
 }
 p.close();
 }
}
