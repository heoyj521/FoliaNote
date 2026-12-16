package dev.folianote.reader;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.parser.*;
import com.itextpdf.text.Rectangle;
final class TextMap implements RenderListener {
    final GlyphLine line;
    final Rectangle box;
    final int rotation;
    TextMap(PdfReader pdf,int page) throws Exception {
        box=pdf.getCropBox(page);
        rotation=pdf.getPageRotation(page);
        boolean side=rotation%180!=0;
        line=new GlyphLine(side?box.getHeight():box.getWidth(),side?box.getWidth():box.getHeight());
        new PdfReaderContentParser(pdf).processContent(page,this);
    }
    float x(Vector v){
        switch(rotation){case 90:return v.get(1)-box.getBottom();case 180:return box.getRight()-v.get(0);case 270:return box.getTop()-v.get(1);default:return v.get(0)-box.getLeft();}
    }
    float y(Vector v){
        switch(rotation){case 90:return v.get(0)-box.getLeft();case 180:return v.get(1)-box.getBottom();case 270:return box.getRight()-v.get(0);default:return box.getTop()-v.get(1);}
    }
    public void renderText(TextRenderInfo run){
        if(run.getTextRenderMode()==7)return;
        for(TextRenderInfo g:run.getCharacterRenderInfos()){
            String t=g.getText();
            if(t==null||t.trim().isEmpty()||t.equals("\u00a0"))continue;
            Vector a=g.getBaseline().getStartPoint(),b=g.getBaseline().getEndPoint();
            float h=Math.abs(y(g.getAscentLine().getStartPoint())-y(a));
            if(h<1)h=g.getAscentLine().getStartPoint().subtract(a).length();
            line.add(Math.min(x(a),x(b)),y(a),Math.abs(x(b)-x(a)),h);
        }
    }
    public void beginTextBlock(){}
    public void endTextBlock(){}
    public void renderImage(ImageRenderInfo image){}
}
