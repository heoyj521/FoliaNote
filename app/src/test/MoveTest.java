package dev.folianote.reader;
import java.util.*;
import dev.folianote.reader.Reader.Mark;
import dev.folianote.reader.Reader.InkGeometry;
class MoveTest {
    public static void main(String[] args){
        Mark m=new Mark(1,.2f,.3f,1234,1.2f,false);
        m.ink=new ArrayList<>(Arrays.asList(.2f,.3f,.6f,.3f,.7f,.6f));m.alpha=73;
        List<Float> rect=Arrays.asList(.1f,.1f,.8f,.1f,.8f,.9f,.1f,.9f);
        assert InkGeometry.enclosed(m,rect);
        List<Float> concave=Arrays.asList(.1f,.1f,.3f,.1f,.3f,.5f,.5f,.5f,.5f,.1f,.8f,.1f,.8f,.9f,.1f,.9f);
        assert !InkGeometry.enclosed(m,concave);
        Mark n=InkGeometry.shift(m,.15f,-.1f);
        assert n.alpha==73&&n.c==m.c&&n.w==m.w&&n.page==1;
        assert m.ink.get(0)==.2f&&n.ink!=m.ink;
        assert !InkGeometry.enclosed(n,rect);
        for(int j=0;j<m.ink.size();j++)assert Math.abs(n.ink.get(j)-m.ink.get(j)-(j%2==0?.15f:-.1f))<.00001f;
        assert InkGeometry.clamp(-.9f,.1f,.7f)==-.1f;
        assert Math.abs(InkGeometry.clamp(.9f,.1f,.7f)-.3f)<.00001f;
        assert ReadingScale.clamp(true,.25f)==.4f;
        assert ReadingScale.turn(true,.5f)==.5f;
        System.out.println("move checks passed");
    }
}
