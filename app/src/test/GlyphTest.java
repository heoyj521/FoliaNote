package dev.folianote.reader;
class GlyphTest {
 public static void main(String[] a){
  GlyphLine p=new GlyphLine(600,800);
  for(int x:new int[]{12,19,30,85,92})p.add(x,60,6,8);
  p.add(15,74,6,8);
  assert p.hit(4,55)==null;
  assert p.hit(27,55)==null;
  assert p.hit(16,65)==null;
  assert new GlyphLine(1,1).hit(0,0)==null;
  GlyphLine.Glyph[] row=p.hit(14,55);
  assert row.length==3;
  float[] s=GlyphLine.span(row,14,120);
  assert s[0]==12&&s[1]==36;
  s=GlyphLine.span(row,32,21);
  assert s[0]==19&&s[1]==36;
  assert p.hit(16,72).length==1;
  System.out.println("8 checks OK");
 }
}
