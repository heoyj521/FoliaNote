package dev.folianote.reader;
class ScriptTest {
 public static void main(String[] args){
    for(float delta:new float[]{-5,3,-3}){
        GlyphLine d=new GlyphLine(600,800);
        for(int y:new int[]{48,60,72})for(int x:new int[]{10,16,22,40,46,52,85,91,97})d.add(x,y,6,8);
        d.add(28,60+delta,6,5);d.add(34,60+delta,6,5);
        GlyphLine.Glyph[] touched=d.hit(30,60+delta-2);
        assert touched!=null && touched.length==8;
        assert touched[3].y==60;
        assert d.range(touched,30).select(55,56).size()==1;
        assert d.range(d.hit(12,45),12).select(50,69).get(1)[1]==58;
        assert d.range(d.hit(12,45),12).select(50,69).size()==3;
    }
    assert ReadingScale.swipe(1.08f)&&!ReadingScale.swipe(1.09f);
    assert ReadingScale.turn(false,1.07f)==1.07f;
    assert ReadingScale.clamp(true,.2f)==.4f&&ReadingScale.clamp(false,.9f)==.9f;
    assert ReadingScale.turn(true,.78f)==.78f;
    System.out.println("script and scale checks OK");
 }
}
