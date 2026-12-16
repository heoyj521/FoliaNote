package dev.folianote.reader;
import android.app.*;
import com.tom_roush.pdfbox.text.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.content.*;
import android.net.Uri;
import java.util.concurrent.*;
import java.util.*;
import java.io.*;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.color.*;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.*;

public class Reader extends Activity {
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    SharedPreferences prefs;
    Sheet sheet;
    TextView status;
    Button mode,hand;
    Button[] pens=new Button[6];
    SeekBar slider;
    static final ExecutorService writes=Executors.newSingleThreadExecutor();
    static final Object ioLock=new Object();
    final Handler ui=new Handler(Looper.getMainLooper());
    Button recolor;
    int eraseMode;
    final String[] erasers={"획 지우개","객체 지우개","박스 지우개"};
    void chooseEraser(){
        new AlertDialog.Builder(this).setTitle("지우개 선택").setSingleChoiceItems(erasers,eraseMode,(d,i)->{
            eraseMode=i;prefs.edit().putInt("eraseMode",i).apply();
            rubber.setText(erasers[i]);select(8);d.dismiss();
            msg(i==0?"닿은 줄이나 획만 지웁니다":i==1?"한 번에 그은 여러 줄을 함께 지웁니다":"사각형 안에 완전히 들어온 줄과 획을 지웁니다");
        }).setNegativeButton("취소",null).show();
    }
    void changeColor(Mark selected){
        ArrayList<Mark> members=new ArrayList<>();
        for(Mark m:marks)if(Groups.same(selected,m))members.add(m);
        Picker p=new Picker(0);
        p.marker=selected.h;((View)p.mark.getParent()).setVisibility(View.GONE);
        p.size.setProgress(Math.max(0,Math.round(selected.w)-1));
        ((View)p.size.getParent()).setVisibility(View.GONE);
        p.transparency.setProgress(Math.round((255-selected.alpha)*100f/255));
        p.update(selected.c,-1);
        ScrollView sc=new ScrollView(this);sc.addView(p);
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle((selected.h?"형광펜":"밑줄")+" "+members.size()+"줄 색 변경").setView(sc).setPositiveButton("적용",null).setNegativeButton("취소",null).show();
        dlg.getButton(-1).setOnClickListener(v->{
            if(!p.valid){msg("색상 값을 확인하세요.");return;}
            int c=selected.c,a=selected.alpha;
            int alpha=p.transparency.getProgress()==Math.round((255-a)*100f/255)?a:p.alpha();
            if(c!=p.ink||a!=alpha){
                for(Mark m:members){m.c=p.ink;m.alpha=alpha;}
                remember(()->{for(Mark m:members){m.c=c;m.alpha=a;}});
                save();
            }
            dlg.dismiss();
        });
    }
    Button rubber;
    ArrayList<Mark> imported=new ArrayList<>();
    ArrayDeque<Runnable> undo=new ArrayDeque<>();
    void remember(Runnable step){undo.push(step);if(undo.size()>100)undo.removeLast();}
    void append(Mark m){marks.add(m);remember(()->marks.remove(m));save();}
    void erase(Mark m){int pos=marks.indexOf(m);marks.remove(pos);remember(()->marks.add(Math.min(pos,marks.size()),m));save();}
    ArrayList<Mark> readPC(File local){
        ArrayList<Mark> result=new ArrayList<>();
        try{
            Pc pc=new Pc(local);
            for(Pc.Item i:pc.items){
                float[] p=i.points;Mark m=new Mark(i.page,p[0],p[1],i.color,Math.max(.1f,i.width),i.high);m.alpha=i.alpha;
                if(i.text!=null)m.note=i.text;
                else if(p.length==4&&p[1]==p[3])m.b=p[2];
                else{m.ink=new ArrayList<>();for(float v:p)m.ink.add(v);}
                result.add(m);
            }
            if(pc.fixes>0)ui.post(()->msg("잘못된 펜 좌표를 발견했습니다. PDF 내보내기로 복구 사본을 만드세요."));
        }catch(Exception|LinkageError e){ui.post(()->msg("기존 PDF 주석을 읽지 못했습니다."));}
        return result;
    }
    void fixInk(PDDocument d)throws IOException{
        for(PDPage page:d.getPages()){
            PDRectangle b=page.getCropBox();int rot=(page.getRotation()%360+360)%360;
            float w=rot%180==0?b.getWidth():b.getHeight(),h=rot%180==0?b.getHeight():b.getWidth();
            for(PDAnnotation a:page.getAnnotations()){
                if(!(a instanceof PDAnnotationMarkup)||!"Ink".equals(a.getSubtype()))continue;
                PDAnnotationMarkup ink=(PDAnnotationMarkup)a;float[][] paths=ink.getInkList();
                if(paths==null)continue;
                boolean changed=false;float l=Float.MAX_VALUE,bt=l,r=-l,t=-l;
                for(float[] q:paths){
                    if(Pc.repair(q,b.getLowerLeftX(),b.getLowerLeftY(),w,h,rot))changed=true;
                    for(int j=0;j+1<q.length;j+=2){l=Math.min(l,q[j]);bt=Math.min(bt,q[j+1]);r=Math.max(r,q[j]);t=Math.max(t,q[j+1]);}
                }
                if(changed){
                    ink.setInkList(paths);ink.setRectangle(new PDRectangle(l-5,bt-5,r-l+10,t-bt+10));
                    ink.getCOSObject().removeItem(com.tom_roush.pdfbox.cos.COSName.AP);ink.constructAppearances(d);
                }
            }
        }
    }
    File latest(Uri u,File old,String code)throws Exception{
        synchronized(ioLock){
            if(prefs.contains("pending:"+u)||prefs.contains("sending:"+u))return old;
            if(prefs.getString("original:"+u,"").equals(prefs.getString("expected:"+u,""))&&!prefs.getString("marks:"+u,"").isEmpty())return old;
            File tmp=File.createTempFile("external",".pdf",getFilesDir());
            try{
                try(InputStream in=getContentResolver().openInputStream(u);FileOutputStream out=new FileOutputStream(tmp)){
                    if(!hash(in,out).equals(code))return old;out.getFD().sync();
                }
                try(PdfRenderer check=new PdfRenderer(ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY))){if(check.getPageCount()<1)return old;}
                File backup=new File(old.getPath()+".previous");
                if(!old.renameTo(backup))return old;
                if(!tmp.renameTo(old)){backup.renameTo(old);return old;}
                prefs.edit().putString("prior:"+u,prefs.getString("marks:"+u,"")).remove("marks:"+u).putString("expected:"+u,code).putString("original:"+u,code).commit();
                return old;
            }finally{tmp.delete();}
        }
    }
    Button sync,inkBtn,noteBtn;
    String provider(Uri u){
        String a=String.valueOf(u.getAuthority());
        return a.contains("google.android.apps.docs")||a.contains("google.drive")?"Google Drive":"파일";
    }
    boolean writable(Uri u){return checkUriPermission(u,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0;}
    static String hash(InputStream in,OutputStream out)throws Exception{
        java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
        byte[] buf=new byte[65536];int len;
        while((len=in.read(buf))!=-1){md.update(buf,0,len);if(out!=null)out.write(buf,0,len);}
        return android.util.Base64.encodeToString(md.digest(),11);
    }
    String fingerprint(Uri u)throws Exception{try(InputStream in=getContentResolver().openInputStream(u)){return hash(in,null);}}
    File base(Uri u)throws Exception{
        return new File(getFilesDir(),hash(new ByteArrayInputStream(u.toString().getBytes("UTF-8")),null)+".pdf");
    }
    File prepare(Uri u)throws Exception{
        synchronized(ioLock){
            File f=base(u);
            if(f.isFile()&&prefs.contains("expected:"+u))return f;
            File tmp=File.createTempFile("source",".pdf",getFilesDir());
            try{
                String code;
                try(InputStream in=getContentResolver().openInputStream(u);FileOutputStream out=new FileOutputStream(tmp)){
                    code=hash(in,out);out.getFD().sync();
                }
                try(PdfRenderer test=new PdfRenderer(ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY))){
                    if(test.getPageCount()==0)throw new IOException();
                }
                if(prefs.contains("expected:"+u)||!tmp.renameTo(f))throw new IOException();
                prefs.edit().putString("expected:"+u,code).putString("original:"+u,code).commit();
                return f;
            }finally{tmp.delete();}
        }
    }
    void statusFor(Uri u,String value){
        prefs.edit().putString("sync:"+u,value).apply();
        ui.post(()->{if(u.equals(doc)&&!isDestroyed())sync.setText(value.equals("자동 저장")?"저장":value.equals("원본 저장됨")?"저장됨":value);});
    }
    void syncDialog(){
        if(doc==null)return;
        Uri u=doc;
        new AlertDialog.Builder(this).setTitle(provider(u)+" · "+sync.getText()).setMessage("서재에 저장된 문서 주소\n"+u+"\n\n원본이 바뀌면 저장을 중지합니다. 권한이 필요하면 같은 파일을 다시 선택하세요.").setPositiveButton("다시 저장",(d,i)->queue(u,0)).setNeutralButton("파일 다시 선택",(d,i)->pick()).setNegativeButton("닫기",null).show();
    }
    void queue(Uri u,long delay){
        String revision=UUID.randomUUID().toString();
        prefs.edit().putString("pending:"+u,revision).apply();
        statusFor(u,"저장 대기");
        ui.postDelayed(()->{
            if(!revision.equals(prefs.getString("pending:"+u,"")))return;
            writes.execute(()->{
                synchronized(ioLock){
                    if(!revision.equals(prefs.getString("pending:"+u,"")))return;
                    File tmp=null;
                    try{
                        if(!writable(u)){statusFor(u,"쓰기 권한 필요");return;}
                        statusFor(u,"원본 저장 중");
                        File f=base(u);
                        String expected=prefs.getString("expected:"+u,"");
                        String actual=fingerprint(u);
                        if(actual.equals(prefs.getString("sending:"+u,"-"))){
                            expected=actual;prefs.edit().putString("expected:"+u,actual).remove("sending:"+u).commit();
                        }
                        if(!actual.equals(expected)){statusFor(u,"외부 변경 · 저장 중지");return;}
                        String raw=prefs.getString("marks:"+u,"");
                        ArrayList<Mark> list=new ArrayList<>();
                        for(String m:raw.split(";"))if(!m.isEmpty())list.add(new Mark(m));
                        tmp=File.createTempFile("marked",".pdf",getCacheDir());
                        try(FileOutputStream out=new FileOutputStream(tmp)){compose(f,list,out,true);}
                        try(PdfRenderer check=new PdfRenderer(ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY))){
                            if(check.getPageCount()!=prefs.getInt("count:"+u,0))throw new IOException();
                        }
                        String next;
                        try(FileInputStream in=new FileInputStream(tmp)){next=hash(in,null);}
                        if(!revision.equals(prefs.getString("pending:"+u,"")))return;
                        if(!expected.equals(fingerprint(u))){statusFor(u,"외부 변경 · 저장 중지");return;}
                        if(!prefs.edit().putString("sending:"+u,next).commit())throw new IOException();
                        try(FileInputStream in=new FileInputStream(tmp);OutputStream out=getContentResolver().openOutputStream(u,"wt")){
                            if(out==null)throw new IOException();
                            hash(in,out);
                        }
                        if(!next.equals(fingerprint(u))){statusFor(u,"저장 확인 필요");return;}
                        prefs.edit().putString("expected:"+u,next).remove("sending:"+u).commit();
                        ui.post(()->{
                            if(revision.equals(prefs.getString("pending:"+u,""))){
                                prefs.edit().remove("pending:"+u).apply();statusFor(u,"원본 저장됨");
                            }
                        });
                    }catch(Exception|LinkageError|OutOfMemoryError e){android.util.Log.w("FoliaNote","write",e);statusFor(u,"저장 보류 · 재시도");}
                    finally{if(tmp!=null)tmp.delete();}
                }
            });
        },delay);
    }
    void editNote(Mark m){
        EditText field=new EditText(this);field.setMinLines(3);field.setHint("메모를 입력하세요");field.setText(m.note);
        AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle("메모").setView(field).setPositiveButton("저장",(v,k)->{
            String note=field.getText().toString().trim();if(note.isEmpty())return;
            String prior=m.note;m.note=note;if(!marks.contains(m))append(m);else{remember(()->m.note=prior);save();}
        }).setNegativeButton("닫기",null);
        if(marks.contains(m))d.setNeutralButton("삭제",(v,k)->{erase(m);});
        d.show();
    }
    int inkColor(){return prefs.getInt("inkColor",0xff1946b9);}
    static float penValue(int step){return step<20?(step+1)/10f:step-17;}
    static int penStep(float w){return Math.max(0,Math.min(27,w<=2?Math.round(w*10)-1:Math.round(w)+17));}
    void outline(Button b,boolean selected){
        android.graphics.drawable.GradientDrawable bg=rounded(selected?0xff236b66:0xff19484b,9);
        bg.setStroke(Math.max(1,dp(1)),selected?0xff9df2d8:0xff507578);
        b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x44ffffff),bg,null));
    }
    class Spectrum extends View{
        float[] hsv=new float[3];int track;
        Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        TextView label;
        Spectrum(int current,TextView text){
            super(Reader.this);label=text;Color.colorToHSV(current,hsv);refreshChip();
        }
        int value(){return Color.HSVToColor(hsv);}
        void refreshChip(){
            label.setBackground(rounded(value(),8));label.setTextColor(Color.luminance(value())>.35?Color.BLACK:Color.WHITE);
            label.setText(String.format(Locale.US,"#%06X    ·    RGB  %d, %d, %d",value()&0xffffff,Color.red(value()),Color.green(value()),Color.blue(value())));
            invalidate();
        }
        protected void onDraw(Canvas c){
            float x=dp(14),end=getWidth()-x,y=dp(14),bottom=getHeight()-dp(64);
            brush.setStyle(Paint.Style.FILL);
            brush.setShader(new LinearGradient(x,0,end,0,Color.WHITE,Color.HSVToColor(new float[]{hsv[0],1,1}),Shader.TileMode.CLAMP));
            c.drawRoundRect(x,y,end,bottom,dp(8),dp(8),brush);
            brush.setShader(new LinearGradient(0,y,0,bottom,0,Color.BLACK,Shader.TileMode.CLAMP));
            c.drawRoundRect(x,y,end,bottom,dp(8),dp(8),brush);
            brush.setShader(new LinearGradient(x,0,end,0,new int[]{Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.MAGENTA,Color.RED},null,Shader.TileMode.CLAMP));
            c.drawRoundRect(x,bottom+dp(24),end,bottom+dp(48),dp(12),dp(12),brush);
            brush.setShader(null);brush.setStyle(Paint.Style.STROKE);
            for(int i=0;i<2;i++){
                brush.setColor(i==0?0x99000000:Color.WHITE);brush.setStrokeWidth(dp(i==0?5:2));
                c.drawCircle(x+hsv[1]*(end-x),y+(1-hsv[2])*(bottom-y),dp(9),brush);
                c.drawCircle(x+hsv[0]/360*(end-x),bottom+dp(36),dp(12),brush);
            }
        }
        public boolean onTouchEvent(MotionEvent e){
            int a=e.getActionMasked();
            if(a==0){track=e.getY()>getHeight()-dp(52)?1:0;getParent().requestDisallowInterceptTouchEvent(true);}
            if(a==1||a==3)getParent().requestDisallowInterceptTouchEvent(false);
            float x=Math.max(0,Math.min(1,(e.getX()-dp(14))/(getWidth()-2f*dp(14))));
            if(track==1)hsv[0]=359.99f*x;
            else{hsv[1]=x;hsv[2]=1-Math.max(0,Math.min(1,(e.getY()-dp(14))/(getHeight()-dp(78)*1f)));}
            refreshChip();return true;
        }
    }
    float inkSize(){return Math.min(10f,prefs.getFloat("fineSize",prefs.getInt("inkSize",2)));}
    int opacity(int n){return Math.round(255*(100-prefs.getInt("trans"+n,n!=6&&high(n)?64:0))/100f);}
    PopupWindow colorsPopup;
    Button hoverTarget;
    final Runnable showQuickMenu=()->{
        Button target=hoverTarget;hoverTarget=null;
        if(target==null||isDestroyed()||isFinishing()||this.atHome||!target.isShown()||!hasWindowFocus()
                ||(colorsPopup!=null&&colorsPopup.isShowing())||sheet.beforeRub!=null||sheet.draft!=null||sheet.actionInk!=0)return;
        if(target==inkBtn)openInkColors();else openToolMenu(target);
    };
    void cancelHover(){hoverTarget=null;ui.removeCallbacks(showQuickMenu);}
    void closeInkColors(){
        cancelHover();
        if(colorsPopup!=null)colorsPopup.dismiss();
    }
    void enableHover(Button button){
        button.setOnHoverListener((v,e)->{
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_HOVER_EXIT&&hoverTarget==button)cancelHover();
            if(action==MotionEvent.ACTION_HOVER_ENTER&&e.getToolType(0)==MotionEvent.TOOL_TYPE_STYLUS){
                cancelHover();hoverTarget=button;ui.postDelayed(showQuickMenu,550);
            }
            return false;
        });
        button.setOnTouchListener((v,e)->{cancelHover();return false;});
    }
    void openToolMenu(Button target){
        boolean erasing=target==rubber;
        String[] options=erasing?erasers:shapes;
        int current=erasing?eraseMode:pickShape;
        LinearLayout body=new LinearLayout(this);body.setOrientation(1);
        body.setPadding(dp(10),dp(6),dp(10),dp(10));body.setBackground(rounded(0xfff5faf9,14));
        title(body,erasing?"지우개 방식":"자유펜 선택 방식",14,0xff285e59,true);
        for(int i=0;i<options.length;i++){
            final int n=i;
            TextView item=new TextView(this);
            item.setText(options[i]+(erasing?"":" 선택")+(current==i?"    ✓":""));
            item.setTextSize(16);item.setTextColor(current==i?Color.WHITE:0xff184343);
            item.setGravity(Gravity.CENTER_VERTICAL);item.setPadding(dp(14),0,dp(12),0);
            item.setBackground(rounded(current==i?0xff1b665e:0xffe5f1ed,9));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(46));lp.topMargin=dp(4);body.addView(item,lp);
            item.setOnClickListener(v->{
                if(erasing){eraseMode=n;rubber.setText(erasers[n]);}
                else{pickShape=n;selectInk.setText(shapes[n]+" 선택");}
                prefs.edit().putInt(erasing?"eraseMode":"pickShape",n).apply();
                select(erasing?8:10);closeInkColors();
            });
        }
        colorsPopup=new PopupWindow(body,dp(198),-2,true);
        colorsPopup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        colorsPopup.setOutsideTouchable(true);colorsPopup.setElevation(dp(12));colorsPopup.showAsDropDown(target,0,dp(5));
    }
    protected void onPause(){closeInkColors();super.onPause();}
    void inkRow(LinearLayout list,String label,Collection<Integer> colors){
        if(colors.isEmpty())return;
        title(list,label,13,0xff29655f,true);
        LinearLayout row=null;
        int count=0;
        for(int value:colors){
            if(count++%6==0){row=new LinearLayout(this);list.addView(row);}
            TextView chip=new TextView(this);chip.setGravity(17);
            chip.setContentDescription(String.format(Locale.US,"#%06X",value&0xffffff));
            if(inkColor()==value){chip.setText("✓");chip.setTextSize(19);chip.setTextColor(Color.luminance(value)>.38?Color.BLACK:Color.WHITE);}
            android.graphics.drawable.GradientDrawable bg=rounded(value,10);
            bg.setStroke(inkColor()==value?dp(2):1,inkColor()==value?0xff16514f:0x40405050);
            chip.setBackground(bg);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(40),dp(40));lp.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(chip,lp);
            chip.setOnClickListener(v->{prefs.edit().putInt("inkColor",value).apply();select(6);inkBtn.invalidate();closeInkColors();});
        }
    }
    void openInkColors(){
        if(isDestroyed()||isFinishing()||atHome||!inkBtn.isShown()||!hasWindowFocus()||(colorsPopup!=null&&colorsPopup.isShowing()))return;
        LinearLayout body=new LinearLayout(this);body.setOrientation(1);body.setPadding(dp(12),dp(6),dp(12),dp(12));body.setBackground(rounded(0xfff5faf9,14));
        title(body,String.format(Locale.US,"자유펜    #%06X",inkColor()&0xffffff),16,0xff123c40,true);
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);
        ArrayList<Integer> favorites=new ArrayList<>();for(int i=0;i<6;i++)favorites.add(color(i));
        inkRow(list,"즐겨찾기 펜",favorites);
        ArrayList<Integer> custom=new ArrayList<>();
        for(String v:prefs.getString("swatches","").split(","))if(!v.isEmpty())custom.add(Integer.parseInt(v));
        inkRow(list,"내 색상",custom);
        inkRow(list,"기본 색상",Arrays.asList(0xff161f26,0xff566575,0xffffffff,0xff1946b9,0xff2982e7,0xff009487,0xff408f40,0xffe8c200,0xfff08715,0xffdf3939,0xffe04b90,0xff8656c6));
        for(String k:new TreeSet<>(prefs.getAll().keySet()))if(k.startsWith("palette:")){
            ArrayList<Integer> values=new ArrayList<>();
            for(String v:prefs.getString(k,"").split(","))if(!v.isEmpty())values.add(Integer.parseInt(v));
            inkRow(list,k.substring(8),values);
        }
        list.measure(View.MeasureSpec.makeMeasureSpec(dp(268),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        body.addView(scroll,-1,Math.min(list.getMeasuredHeight(),Math.min(dp(330),shell.getHeight()/2)));
        Button options=new Button(this);options.setText("색상 · 굵기 · 투명도 설정");options.setTextColor(Color.WHITE);outline(options,false);
        body.addView(options,-1,dp(44));options.setOnClickListener(v->{closeInkColors();inkOptions();});
        colorsPopup=new PopupWindow(body,dp(292),-2,true);
        colorsPopup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        colorsPopup.setElevation(dp(12));colorsPopup.setOutsideTouchable(true);colorsPopup.showAsDropDown(inkBtn,0,dp(5));
    }

    void inkOptions(){
        Picker p=new Picker(6);
        ScrollView sc=new ScrollView(this);sc.addView(p);
        new AlertDialog.Builder(this).setTitle("자유펜 · 색과 굵기").setView(sc).setPositiveButton("저장",(d,i)->{
            if(p.valid){prefs.edit().putInt("inkColor",p.ink).putFloat("fineSize",p.weight()).putInt("trans6",p.transparency.getProgress()).apply();select(6);}
        }).setNegativeButton("취소",null).show();
    }
    Uri doc;
    int index,total,active=-1;
    boolean vertical,opening;
    PdfRenderer pdf;
    float[] ratios;
    ArrayList<Mark> marks=new ArrayList<>();
    int[] palette={0xffffcf26,0xff5edd99,0xfffb90ba,0xffe64335,0xff2875dc,0xff854cc9,0xff202929,0xffff8528};
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    void msg(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
    LinearLayout bar(){
        LinearLayout l=new LinearLayout(this);l.setGravity(17);l.setBackgroundColor(0xff123c40);return l;
    }
    class ActionIcon extends android.graphics.drawable.Drawable {
        final String id;
        ActionIcon(String name){id=name;int side=dp(name.equals("자유펜")?26:18);setBounds(0,0,side,side);}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        public void setAlpha(int a){}
        public void setColorFilter(ColorFilter f){}
        public void draw(Canvas c){
            c.save();c.translate(getBounds().left,getBounds().top);c.scale(getBounds().width()/24f,getBounds().height()/24f);
            Paint p=new Paint(3);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.8f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(0xffb8f4e4);
            Path path=new Path();
            switch(id){
                case "서재":c.drawRoundRect(3,4,8,20,1,1,p);c.drawLine(11,4,11,20,p);path.moveTo(14,6);path.lineTo(18,5);path.lineTo(21,19);path.lineTo(17,20);path.close();break;
                case "PDF 열기":path.moveTo(3,18);path.lineTo(3,5);path.lineTo(10,5);path.lineTo(12,8);path.lineTo(20,8);path.lineTo(20,11);path.moveTo(3,19);path.lineTo(6,11);path.lineTo(22,11);path.lineTo(19,19);path.close();break;
                case "원본":path.moveTo(6,18);path.cubicTo(-1,17,1,8,7,9);path.cubicTo(9,1,19,4,18,10);path.cubicTo(24,10,23,18,18,18);path.close();break;
                case "입력":path.moveTo(3,21);path.lineTo(5,15);path.lineTo(17,3);path.lineTo(21,7);path.lineTo(9,19);path.close();c.drawLine(14,6,18,10,p);break;
                case "맞춤":c.drawLine(4,5,20,5,p);c.drawLine(12,5,12,19,p);c.drawLine(8,19,16,19,p);break;
                case "보기":
                    if(vertical){
                        c.drawRoundRect(4,2,20,10,2,2,p);c.drawRoundRect(4,14,20,22,2,2,p);
                    }else{
                        c.drawRoundRect(1,5,10.5f,19,1.6f,1.6f,p);c.drawRoundRect(13.5f,5,23,19,1.6f,1.6f,p);
                    }
                    break;
                case "화면 맞춤":for(int i=0;i<4;i++){c.drawLine(4,9,4,4,p);c.drawLine(4,4,9,4,p);c.rotate(90,12,12);}break;
                case "실행 취소":path.moveTo(9,4);path.lineTo(3,10);path.lineTo(9,16);path.moveTo(3,10);path.cubicTo(16,8,20,11,21,19);break;
                case "PDF 내보내기":path.moveTo(4,14);path.lineTo(4,20);path.lineTo(20,20);path.lineTo(20,14);path.moveTo(7,8);path.lineTo(12,3);path.lineTo(17,8);c.drawLine(12,3,12,15,p);break;
                case "이동":for(int i=0;i<4;i++){c.drawLine(12,12,12,3,p);c.drawLine(9,6,12,3,p);c.drawLine(15,6,12,3,p);c.rotate(90,12,12);}break;
                case "자유펜":path.moveTo(2,17);path.cubicTo(20,-8,19,2,8,16);path.cubicTo(3,25,16,11,16,15);path.quadTo(16,21,22,16);break;
                case "색 변경":c.drawCircle(12,12,9,p);c.drawCircle(8,10,1,p);c.drawCircle(13,7,1,p);c.drawCircle(16,12,1,p);path.moveTo(7,19);path.quadTo(13,11,17,19);break;
                case "선택":p.setPathEffect(new DashPathEffect(new float[]{3,2},0));c.drawRoundRect(3,4,21,20,3,3,p);break;
                case "지우개":path.moveTo(3,14);path.lineTo(14,3);path.lineTo(21,10);path.lineTo(11,20);path.lineTo(9,20);path.close();c.drawLine(8,9,15,16,p);c.drawLine(9,20,21,20,p);break;
                case "메모":path.moveTo(4,4);path.lineTo(20,4);path.lineTo(20,15);path.lineTo(15,20);path.lineTo(4,20);path.close();path.moveTo(15,20);path.lineTo(15,15);path.lineTo(20,15);c.drawLine(8,9,16,9,p);c.drawLine(8,12,12,12,p);break;
                case "이전":case "다음":if(id.equals("다음"))c.rotate(180,12,12);path.moveTo(15,5);path.lineTo(8,12);path.lineTo(15,19);break;
            }
            if(id.equals("자유펜")){
                p.setStrokeWidth(5.1f);p.setColor(Color.luminance(inkColor())<.3f?0xffd6ece8:0xff0c393b);c.drawPath(path,p);
                p.setStrokeWidth(3.4f);p.setColor(inkColor());
            }
            c.drawPath(path,p);c.restore();
        }
    }
    void icon(Button b,String name){
        b.setCompoundDrawablePadding(dp(5));b.setCompoundDrawables(new ActionIcon(name),null,null,null);
    }

    Button btn(LinearLayout row,String title,View.OnClickListener event){
        Button b=new Button(this);b.setText(title);b.setTextSize(14);b.setSingleLine();b.setAllCaps(false);if(!title.isEmpty()&&!title.startsWith("＋"))icon(b,title);b.setTextColor(Color.WHITE);
        outline(b,false);b.setPadding(dp(8),0,dp(8),0);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setOnClickListener(event);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(44));lp.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(b,lp);return b;
    }
    void strip(LinearLayout root,LinearLayout row){
        HorizontalScrollView h=new HorizontalScrollView(this);h.setFillViewport(true);h.addView(row);root.addView(h,-1,-2);
    }
    LinearLayout reader;
    FrameLayout shell;
    ScrollView library;
    boolean atHome;
    android.graphics.drawable.GradientDrawable rounded(int color,int radius){
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(color);bg.setCornerRadius(dp(radius));return bg;
    }
    TextView title(LinearLayout parent,String text,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(text);t.setTextColor(color);t.setTextSize(size);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0,dp(6),0,dp(6));parent.addView(t);return t;
    }
    String name(Uri u){
        try(android.database.Cursor c=getContentResolver().query(u,new String[]{"_display_name"},null,null,null)){
            if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)return c.getString(0);
        }catch(Exception ignored){}
        return null;
    }
    String fallback(String key){
        String s=Uri.parse(key).getLastPathSegment();
        if(s==null)return "이전 논문";
        return s.substring(s.lastIndexOf('/')+1);
    }
    void home(){
        sheet.stop();atHome=true;reader.setVisibility(View.GONE);
        if(library!=null)shell.removeView(library);
        library=new ScrollView(this);library.setFillViewport(true);library.setBackgroundColor(0xfff1f5f2);shell.addView(library);
        boolean wide=getResources().getConfiguration().screenWidthDp>=600;
        int margin=dp(wide?36:16);
        LinearLayout list=new LinearLayout(this);list.setOrientation(1);list.setPadding(margin,dp(20),margin,dp(36));library.addView(list);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(rounded(0xff123c40,20));header.setPadding(dp(6),dp(5),dp(wide?24:12),dp(5));list.addView(header,-1,-2);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.folia_mark);header.addView(logo,dp(wide?88:60),dp(wide?88:60));
        TextView brand=title(header,"FoliaNote",wide?32:23,0xfff7fced,true);
        brand.setTypeface(Typeface.create("serif",Typeface.BOLD));brand.setLetterSpacing(-.02f);
        brand.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        Button open=btn(header,"PDF 열기",v->pick());open.setText("＋ PDF 열기");open.setCompoundDrawables(null,null,null,null);
        open.setBackground(rounded(0xffbde6cf,12));open.setTextColor(0xff123c40);open.setPadding(dp(wide?18:9),0,dp(wide?18:9),0);
        TextView legal=title(list,"FoliaNote 1.0.1  ·  AGPL v3  ·  소스 코드 및 라이선스",13,0xff215950,false);
        legal.setPadding(dp(10),dp(14),dp(10),dp(14));
        legal.setOnClickListener(v->{
            StringBuilder info=new StringBuilder("FoliaNote © 2026 heoyj521\nGNU AGPL v3 · 보증 없이 제공됩니다. 이 라이선스에 따라 수정 및 재배포할 수 있습니다.\nhttps://github.com/heoyj521/FoliaNote\n");
            for(String file:new String[]{"THIRD_PARTY_NOTICES.md","LICENSE","iText-LICENSE.txt","iText-NOTICE.txt","Apache-2.0.txt"}){
                try(BufferedReader in=new BufferedReader(new InputStreamReader(getAssets().open("legal/"+file),"UTF-8"))){
                    info.append("\n").append(file).append("\n");
                    String line;
                    while((line=in.readLine())!=null)info.append(line).append('\n');
                }catch(IOException e){info.append(file).append(" unavailable\n");}
            }
            new AlertDialog.Builder(this).setTitle("FoliaNote").setMessage(info.toString()).setPositiveButton("닫기",null).show();
        });
        ArrayList<String> keys=new ArrayList<>();
        for(Map.Entry<String,?> e:prefs.getAll().entrySet())if(e.getValue() instanceof Integer&&e.getKey().startsWith("content://"))keys.add(e.getKey());
        keys.sort((a,b)->Long.compare(prefs.getLong("time:"+b,0),prefs.getLong("time:"+a,0)));
        if(keys.isEmpty()){
            TextView empty=title(list,"첫 논문을 열어 보세요",23,0xff123c40,true);
            empty.setPadding(0,dp(60),0,dp(6));empty.setGravity(17);empty.setWidth(getResources().getDisplayMetrics().widthPixels);
            TextView intro=title(list,"기기나 Google Drive에서 PDF를 고르면\n마지막으로 읽은 쪽이 서재에 남습니다.",16,0xff486864,false);
            intro.setGravity(17);intro.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));return;
        }
        LinearLayout controls=new LinearLayout(this);controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(0,dp(22),0,dp(14));list.addView(controls,-1,-2);
        TextView heading=title(controls,"서재  "+keys.size(),21,0xff123c40,true);
        heading.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        EditText search=new EditText(this);search.setSingleLine();search.setHint("논문 제목 검색");search.setTextSize(15);
        search.setTextColor(0xff163c40);search.setHintTextColor(0xff557670);
        android.graphics.drawable.GradientDrawable border=rounded(Color.WHITE,13);border.setStroke(dp(1),0xffd7e3de);
        search.setBackground(border);search.setPadding(dp(16),0,dp(12),0);search.setInputType(0x80001);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        controls.addView(search,dp(wide?310:160),dp(44));
        list.setFocusableInTouchMode(true);list.requestFocus();
        ArrayList<LinearLayout> cards=new ArrayList<>();ArrayList<TextView> names=new ArrayList<>();
        TextView noMatch=title(list,"일치하는 논문이 없습니다.",16,0xff486864,false);noMatch.setVisibility(View.GONE);
        Runnable filter=()->{
            String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
            int found=0;
            for(int i=0;i<cards.size();i++){
                boolean match=names.get(i).getText().toString().toLowerCase(Locale.ROOT).contains(query);
                cards.get(i).setVisibility(match?View.VISIBLE:View.GONE);if(match)found++;
            }
            noMatch.setVisibility(found==0?View.VISIBLE:View.GONE);
            heading.setText((query.isEmpty()?"서재  ":"검색  ")+found);
        };
        for(String key:keys){
            Uri u=Uri.parse(key);int p=prefs.getInt(key,0)+1,n=prefs.getInt("count:"+key,0);
            boolean recent=cards.isEmpty()&&prefs.getLong("time:"+key,0)>0;
            LinearLayout card=new LinearLayout(this);card.setOrientation(1);cards.add(card);
            android.graphics.drawable.GradientDrawable background=rounded(recent?0xffdaeee3:Color.WHITE,16);
            background.setStroke(dp(1),recent?0xffb9d9c9:0xffdfe8e3);card.setBackground(background);
            int pad=dp(wide?22:16);card.setPadding(pad,dp(recent?14:9),pad,dp(recent?18:12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(12);list.addView(card,lp);
            String state=prefs.getString("sync:"+key,"");
            String meta=provider(u)+(state.isEmpty()?"":"   ·   "+state);
            title(card,(recent?"이어 읽기     ":"")+meta,13,0xff28675b,recent);
            String label=prefs.getString("name:"+key,null);
            TextView file=title(card,label==null?fallback(key):label,recent?22:17,0xff123c40,true);
            names.add(file);file.setMaxLines(recent?4:3);file.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if(label==null)worker.execute(()->{
                String value=name(u);if(value!=null){prefs.edit().putString("name:"+key,value).apply();runOnUiThread(()->{file.setText(value);filter.run();});}
            });
            title(card,(n>0?p+" / "+n+"쪽   ·   "+percent(p,n)+"%":p+"쪽까지 읽음   ·   권한이 만료되면 다시 선택하세요.")+"    ›",14,0xff216657,true);
            if(n>0){
                ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
                progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffc8ded4));
                progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff287e68));progress.setMax(n);progress.setProgress(p);card.addView(progress,-1,dp(8));
            }
            card.setOnClickListener(v->{if(!opening){
                android.view.inputmethod.InputMethodManager keyboard=getSystemService(android.view.inputmethod.InputMethodManager.class);
                if(keyboard!=null)keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);
                open(u);
            }});
        }
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence t,int a,int b,int c){}
            public void onTextChanged(CharSequence t,int a,int b,int c){filter.run();}
            public void afterTextChanged(android.text.Editable t){}
        });
    }

    int percent(int p,int n){return n<=0?0:Math.min(100,Math.round(100f*p/n));}
    public void onBackPressed(){if(atHome)super.onBackPressed();else home();}
    public void onCreate(Bundle state){
        super.onCreate(state);prefs=getPreferences(0);vertical=prefs.getBoolean("vertical",true);
        getWindow().setStatusBarColor(0xff123c40);
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);
        LinearLayout top=bar(),tools=bar(),bottom=bar();
        btn(top,"서재",v->home());
        btn(top,"PDF 열기",v->pick());
        sync=btn(top,"원본",v->{if(doc==null)return;
            if(prefs.contains("pending:"+doc)&&writable(doc))queue(doc,0);else syncDialog();
        });
        sync.setText("저장");sync.setOnLongClickListener(v->{syncDialog();return true;});
        btn(top,"PDF 내보내기",v->{if(doc!=null && !opening)startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/pdf").putExtra(Intent.EXTRA_TITLE,"FoliaNote-marked.pdf"),2);});
        mode=btn(top,"",v->{vertical=!vertical;mode.invalidate();sheet.zoom=1;prefs.edit().putBoolean("vertical",vertical).apply();go(index);});
        Button sizeMenu=btn(top,"배율",v->scaleMenu());icon(sizeMenu,"화면 맞춤");
        penOnly=prefs.getBoolean("spen",false);snap=prefs.getBoolean("snap",true);
        inputButton=btn(top,"",v->{penOnly=!penOnly;showModes();msg(penOnly?"손가락으로 이동 · S펜으로 표시":"손가락과 펜 모두 표시 가능");});
        snapButton=btn(top,"",v->{snap=!snap;showModes();msg(snap?"첫 글자에서 마지막 줄의 글자까지 드래그하세요":"어디서나 가로로 그으세요");});
        snapButton.setOnLongClickListener(v->{
            if(!snap)return false;
            GlyphLine g=pages.get(index);
            if(g!=null&&g.error!=null){msg("분석 실패 · "+g.error+" · 다시 시도합니다.");pages.remove(index);}
            else{preview=!preview;msg(preview?"인식한 글자를 파란색으로 표시합니다.":"글자 미리보기를 껐습니다.");}
            sheet.invalidate();return true;
        });
        btn(top,"실행 취소",v->{sheet.clearMove();if(!undo.isEmpty()){undo.pop().run();save();}else msg("이번에 편집한 기록이 없습니다.");});
        icon(inputButton,"입력");icon(snapButton,"맞춤");icon(mode,"보기");strip(root,top);
        hand=btn(tools,"이동",v->select(-1));
        inkBtn=btn(tools,"자유펜",v->select(6));enableHover(inkBtn);inkBtn.setOnLongClickListener(v->{inkOptions();return true;});
        pickShape=prefs.getInt("pickShape",0);
        selectInk=btn(tools,"선택",v->{if(active==10)chooseShape();else select(10);});
        selectInk.setText(shapes[pickShape]+" 선택");
        selectInk.setOnLongClickListener(v->{chooseShape();return true;});
        eraseMode=prefs.getInt("eraseMode",0);
        rubber=btn(tools,"지우개",v->{if(active==8)chooseEraser();else select(8);});
        rubber.setText(erasers[eraseMode]);rubber.setOnLongClickListener(v->{chooseEraser();return true;});
        enableHover(selectInk);enableHover(rubber);recolor=btn(tools,"색 변경",v->{select(9);msg("색을 바꿀 형광펜이나 밑줄을 누르세요.");});
        noteBtn=btn(tools,"메모",v->select(7));
        for(int i=0;i<6;i++){
            final int n=i;
            pens[i]=btn(tools,"",v->select(n));
            pens[i].setOnLongClickListener(v->{configure(n);return true;});
        }
        strip(root,tools);
        sheet=new Sheet();root.addView(sheet,new LinearLayout.LayoutParams(-1,0,1));
        btn(bottom,"이전",v->go(index-1));
        slider=new SeekBar(this);bottom.addView(slider,new LinearLayout.LayoutParams(0,dp(44),1));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){if(user&&total>0)go(p);}
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
        });
        status=btn(bottom,"",v->jump());
        btn(bottom,"다음",v->go(index+1));root.addView(bottom);
        reader=root;shell=new FrameLayout(this);shell.addView(reader);setContentView(shell);showModes();select(-1);refresh();
        if(state!=null&&state.containsKey("uri"))open(Uri.parse(state.getString("uri")));else home();
    }
    boolean penOnly,snap;
    Button inputButton,snapButton;
    boolean preview;
    void showModes(){
        inputButton.setText(penOnly?"S펜 전용":"손가락 + 펜");
        if(!snap)preview=false;snapButton.setText(snap?"글자 맞춤":"자유선");
        outline(inputButton,penOnly);
        outline(snapButton,snap);
        prefs.edit().putBoolean("spen",penOnly).putBoolean("snap",snap).apply();
        sheet.invalidate();
    }
    final ExecutorService textWorker=Executors.newSingleThreadExecutor();
    final android.util.LruCache<Integer,GlyphLine> pages=new android.util.LruCache<>(5);
    com.itextpdf.text.pdf.PdfReader mapped; PDDocument source;
    volatile int generation;
    boolean reading;
    void clearText(){
        generation++;pages.evictAll();
        textWorker.execute(()->{if(mapped!=null){mapped.close();mapped=null;}if(source!=null)try{source.close();}catch(IOException ignored){}source=null;});
    }
    void extract(int page){
        if(reading||!snap||isDestroyed()||pages.get(page)!=null)return;
        reading=true;
        int current=generation;
        Uri uri=doc;
        textWorker.execute(()->{
            GlyphLine result=null;
            try{
                try{
                    if(mapped==null)try(InputStream in=new FileInputStream(base(uri))){
                        mapped=new com.itextpdf.text.pdf.PdfReader(in);
                    }
                    result=new TextMap(mapped,page+1).line;
                }catch(Exception|LinkageError err){android.util.Log.w("FoliaNote","map",err);}
                if(result==null||result.all.isEmpty()){
                if(source==null){
                    PDFBoxResourceLoader.init(getApplicationContext());
                    try(InputStream in=new FileInputStream(base(uri))){source=PDDocument.load(in);}
                }
                PDPage p=source.getPage(page);
                PDRectangle box=p.getCropBox();
                boolean side=p.getRotation()%180!=0;
                GlyphLine line=new GlyphLine(side?box.getHeight():box.getWidth(),side?box.getWidth():box.getHeight());
                PDFTextStripper reader=new PDFTextStripper(){
                    protected void processTextPosition(TextPosition t){
                        String s=t.getUnicode();
                        if(s!=null&&!s.trim().isEmpty()&&!s.equals("\u00a0"))
                            line.add(t.getX(),t.getY(),t.getWidth(),t.getHeight());
                    }
                };
                reader.setStartPage(page+1);reader.setEndPage(page+1);reader.getText(source);
                result=line;}
            }catch(Exception|LinkageError|OutOfMemoryError e){android.util.Log.w("FoliaNote","text",e);
                result=new GlyphLine(1,1);Throwable cause=e;
                for(int depth=0;depth<6&&cause.getCause()!=null;depth++)cause=cause.getCause();
                result.error=cause.getClass().getSimpleName();}
            GlyphLine ready=result==null?new GlyphLine(1,1):result;
            runOnUiThread(()->{reading=false;if(current==generation)pages.put(page,ready);sheet.invalidate();});
        });
    }
    void pick(){if(!opening)startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addFlags(67).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"),1);}
    protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        if(code==1){
            try{getContentResolver().takePersistableUriPermission(data.getData(),data.getFlags()&3);}catch(Exception denied){try{getContentResolver().takePersistableUriPermission(data.getData(),1);}catch(Exception ignored){}}
            open(data.getData());
        }else if(code==2&&doc!=null)export(data.getData());
    }
    void jump(){
        if(total==0)return;
        EditText e=new EditText(this);e.setInputType(2);e.setHint("1 – "+total);
        new AlertDialog.Builder(this).setTitle("페이지 이동").setView(e).setPositiveButton("이동",(d,w)->{
            try{int n=Integer.parseInt(e.getText().toString());if(n<1||n>total)throw new NumberFormatException();go(n-1);}
            catch(Exception ex){msg("1부터 "+total+" 사이의 번호를 입력하세요.");}
        }).setNegativeButton("취소",null).show();
    }
    int color(int n){return prefs.getInt("c"+n,palette[n]);}
    boolean high(int n){return prefs.getBoolean("h"+n,n<3);}
    int width(int n){return prefs.getInt("w"+n,n<3?12:2);}
    class ToolIcon extends android.graphics.drawable.Drawable {
        final boolean marker,chosen;final int ink;
        ToolIcon(boolean m,int c,boolean selected){marker=m;ink=c;chosen=selected;setBounds(0,0,dp(44),dp(38));}
        public void draw(Canvas c){
            c.save();c.translate(getBounds().left,getBounds().top);c.scale(getBounds().width()/48f,getBounds().height()/42f);
            Paint p=new Paint(3);p.setColor(chosen?0xffffffff:0xff23464d);
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            if(marker){
                c.save();c.translate(23,17);c.rotate(39);
                c.drawRoundRect(-6,-15,6,6,2,2,p);
                Path tip=new Path();tip.moveTo(-6,5);tip.lineTo(6,5);tip.lineTo(3,10);tip.lineTo(-3,10);tip.close();c.drawPath(tip,p);
                p.setColor(ink);c.drawRoundRect(-4,-12,4,3,1,1,p);c.drawRect(-2.6f,10,2.6f,14,p);
                p.setColor(0x77ffffff);c.drawRoundRect(-3,-11,-1,1,1,1,p);c.restore();
            }else{
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3.3f);
                Path u=new Path();u.moveTo(16,7);u.lineTo(16,18);u.cubicTo(16,29,32,29,32,18);u.lineTo(32,7);c.drawPath(u,p);
                p.setStyle(Paint.Style.FILL);
            }
            p.setColor(0x55203038);c.drawRoundRect(4,31,44,40,4,4,p);
            p.setColor(ink);c.drawRoundRect(5,32,43,39,3,3,p);c.restore();
        }
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        public void setAlpha(int a){}
        public void setColorFilter(ColorFilter f){}
    }
    void decorate(Button b,boolean marker,int ink,boolean chosen){
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(chosen?0xff18645f:0xfff4f8f8);bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1),chosen?0xff83e6cf:0xffc9dbd9);b.setBackground(bg);
        b.setPadding(dp(7),0,dp(7),0);b.setText("");b.setCompoundDrawables(new ToolIcon(marker,ink,chosen),null,null,null);
        b.setContentDescription((marker?"형광펜":"밑줄")+(chosen?" 선택됨":""));
    }
    void select(int n){
        sheet.clearMove();outline(selectInk,n==10);
        outline(rubber,n==8);outline(recolor,n==9);
        inkBtn.invalidate();outline(inkBtn,n==6);outline(noteBtn,n==7);
        active=n;outline(hand,n<0);
        for(int i=0;i<6;i++){
            decorate(pens[i],high(i),color(i),i==n);
            pens[i].setContentDescription((i+1)+"번 "+pens[i].getContentDescription()+" 굵기 "+width(i));
        }
    }
    class Picker extends LinearLayout {
        int ink;boolean lock,valid,marker;
        EditText[] fields=new EditText[4];
        Button mark,under;
        TextView sample;
        SeekBar size;
        LinearLayout saved;
        void palette(){
            saved.removeAllViews();
            LinearLayout actions=bar();saved.addView(actions);
            btn(actions,"＋ 현재 색 저장",v->{
                if(!valid){msg("색상 값을 확인하세요.");return;}
                ArrayList<String> list=new ArrayList<>(Arrays.asList(prefs.getString("swatches","").split(",")));
                list.remove("");list.remove(""+ink);list.add(0,""+ink);
                prefs.edit().putString("swatches",android.text.TextUtils.join(",",list)).apply();palette();
            });
            btn(actions,"＋ 팔레트 만들기",v->{
                EditText name=new EditText(Reader.this);name.setHint("예: 논문 리뷰");name.setSingleLine();
                new AlertDialog.Builder(Reader.this).setTitle("현재 펜 6개의 색 저장").setView(name).setPositiveButton("저장",(d,i)->{
                    String key=name.getText().toString().trim();if(key.isEmpty())return;
                    StringBuilder s=new StringBuilder();
                    for(int j=0;j<6;j++)s.append(color(j)).append(",");
                    prefs.edit().putString("palette:"+key,s.toString()).apply();palette();
                }).setNegativeButton("취소",null).show();
            });
            String custom=prefs.getString("swatches","");
            if(!custom.isEmpty())colors("내 색상",custom,null);
            for(String k:new TreeSet<>(prefs.getAll().keySet()))if(k.startsWith("palette:"))colors(k.substring(8),prefs.getString(k,""),k);
        }
        void colors(String label,String values,String key){
            TextView line=title(saved,label+"   ·   길게 눌러 삭제",13,0xff27847b,true);
            if(key!=null)line.setOnLongClickListener(v->{removeColor(key,null);return true;});
            HorizontalScrollView scroll=new HorizontalScrollView(Reader.this);saved.addView(scroll);
            LinearLayout row=new LinearLayout(Reader.this);scroll.addView(row);
            for(String s:values.split(",")){
                int val=Integer.parseInt(s);View chip=new View(Reader.this);
                android.graphics.drawable.GradientDrawable bg=rounded(val,8);bg.setStroke(1,0x66445555);chip.setBackground(bg);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(42),dp(40));lp.rightMargin=dp(5);row.addView(chip,lp);
                chip.setOnClickListener(v->update(val,-1));chip.setOnLongClickListener(v->{removeColor(key,s);return true;});
            }
        }
        void removeColor(String k,String value){
            new AlertDialog.Builder(Reader.this).setMessage(k==null?"저장한 색을 삭제할까요?":"이 팔레트 전체를 삭제할까요?").setPositiveButton("삭제",(d,i)->{
                if(k==null){
                    ArrayList<String> list=new ArrayList<>(Arrays.asList(prefs.getString("swatches","").split(",")));
                    list.remove(value);prefs.edit().putString("swatches",android.text.TextUtils.join(",",list)).apply();
                }else prefs.edit().remove(k).apply();
                palette();
            }).setNegativeButton("취소",null).show();
        }
        boolean free;
        SeekBar transparency;
        View paper;
        float weight(){return free?penValue(size.getProgress()):size.getProgress()+1;}
        int alpha(){return Math.round(255*(100-transparency.getProgress())/100f);}
        void spectrum(){
            LinearLayout body=new LinearLayout(Reader.this);body.setOrientation(1);body.setPadding(dp(12),0,dp(12),dp(4));
            TextView label=new TextView(Reader.this);label.setGravity(17);label.setTextSize(15);
            Spectrum picker=new Spectrum(ink,label);body.addView(picker,-1,dp(270));body.addView(label,-1,dp(48));
            ScrollView wrap=new ScrollView(Reader.this);wrap.addView(body);
            new AlertDialog.Builder(Reader.this).setTitle("색상 선택").setView(wrap).setPositiveButton("적용",(d,i)->update(picker.value(),-1)).setNegativeButton("취소",null).show();
        }
        LinearLayout scaleRow(String name,SeekBar seek){
            LinearLayout row=new LinearLayout(Reader.this);row.setGravity(Gravity.CENTER_VERTICAL);
            TextView t=new TextView(Reader.this);t.setText(name);t.setWidth(dp(54));row.addView(t);
            row.addView(seek,new LinearLayout.LayoutParams(0,dp(42),1));return row;
        }
        void initSliders(int n){
            size=new SeekBar(Reader.this);size.setMax(free?27:23);size.setProgress(free?penStep(inkSize()):width(n)-1);
            transparency=new SeekBar(Reader.this);transparency.setMax(95);
            transparency.setProgress(prefs.getInt("trans"+n,marker?64:0));
            paper=new View(Reader.this){
                protected void onDraw(Canvas c){
                    Paint p=new Paint(3);float mid=getHeight()/2f,w=getWidth();
                    c.drawColor(0xfffafaf7);p.setColor(0xff253737);p.setTextSize(dp(17));p.setTextAlign(Paint.Align.CENTER);
                    c.drawText("FoliaNote    논문 미리보기",w/2,mid+dp(6),p);
                    p.setColor(ink);p.setAlpha(alpha());p.setStrokeWidth(weight()*getResources().getDisplayMetrics().density*1.35f);p.setStrokeCap(Paint.Cap.ROUND);
                    if(free){
                        p.setStyle(Paint.Style.STROKE);Path path=new Path();path.moveTo(w*.12f,mid+dp(10));path.cubicTo(w*.34f,-dp(18),w*.56f,getHeight()+dp(18),w*.88f,mid-dp(9));c.drawPath(path,p);
                    }else{float y=marker?mid:mid+dp(11);c.drawLine(w*.12f,y,w*.88f,y,p);}
                }
            };
            addView(paper,-1,dp(52));addView(scaleRow("굵기",size));addView(scaleRow("투명도",transparency));
            SeekBar.OnSeekBarChangeListener listener=new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar s,int v,boolean u){preview();}
                public void onStartTrackingTouch(SeekBar s){}
                public void onStopTrackingTouch(SeekBar s){}
            };
            size.setOnSeekBarChangeListener(listener);transparency.setOnSeekBarChangeListener(listener);
            Button spec=new Button(Reader.this);spec.setText("색상 선택   ›");spec.setTextSize(15);spec.setTextColor(Color.WHITE);outline(spec,false);spec.setOnClickListener(v->spectrum());addView(spec,-1,dp(44));
        }
        Picker(int n){
            super(Reader.this);setOrientation(VERTICAL);setPadding(dp(16),dp(6),dp(16),dp(8));
            free=n==6;marker=!free&&high(n);
            LinearLayout tools=bar();addView(tools);
            mark=btn(tools,"",v->type(true));under=btn(tools,"",v->type(false));
            sample=new TextView(Reader.this);sample.setGravity(17);sample.setTextSize(16);addView(sample,-1,dp(44));
            if(free)tools.setVisibility(View.GONE);
            initSliders(n);
            int[] shades={0xfffe6460,0xffff9438,0xffffd32c,0xffa8e34a,0xff48d596,0xff38cbdc,0xff5c9aff,0xff9677fa,0xffe986e0,0xffff91b2};
            for(int k=0;k<4;k++){
                LinearLayout row=new LinearLayout(Reader.this);addView(row);
                for(int j=0;j<10;j++){
                    int base=shades[j];float[] hsv=new float[3];Color.colorToHSV(base,hsv);
                    if(k==0)hsv[1]*=.42f;
                    if(k==2){hsv[1]=.94f;hsv[2]=.70f;}
                    int val=k==3?Color.rgb(255-28*j,255-28*j,255-28*j):Color.HSVToColor(hsv);
                    View v=new View(Reader.this);android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();
                    d.setColor(val);d.setCornerRadius(dp(6));d.setStroke(1,0x33555555);v.setBackground(d);
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(33),1);lp.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(v,lp);
                    v.setOnClickListener(z->update(val,-1));
                }
            }
            LinearLayout inputs=new LinearLayout(Reader.this);addView(inputs);
            for(int i=0;i<4;i++){
                final int f=i;
                LinearLayout col=new LinearLayout(Reader.this);col.setOrientation(VERTICAL);
                inputs.addView(col,new LinearLayout.LayoutParams(0,-2,i==0?2:1));
                TextView t=new TextView(Reader.this);t.setText(new String[]{"HEX","R","G","B"}[i]);col.addView(t);
                EditText e=new EditText(Reader.this);fields[i]=e;col.addView(e);
                e.setSingleLine();e.setTextSize(15);e.setInputType(i==0?0x80001:2);
                e.addTextChangedListener(new android.text.TextWatcher(){
                    public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                    public void onTextChanged(CharSequence s,int a,int b,int c){}
                    public void afterTextChanged(android.text.Editable s){
                        if(lock)return;
                        try{
                            if(f==0){
                                String h=s.toString().trim();
                                if(!h.matches("#?[0-9A-Fa-f]{6}"))throw new Exception();
                                update(Color.parseColor(h.startsWith("#")?h:"#"+h),0);
                            }else{
                                int[] rgb=new int[3];
                                for(int a=0;a<3;a++){rgb[a]=Integer.parseInt(fields[a+1].getText().toString());if(rgb[a]<0||rgb[a]>255)throw new Exception();}
                                update(Color.rgb(rgb[0],rgb[1],rgb[2]),f);
                            }
                        }catch(Exception ex){valid=false;sample.setText("HEX 6자리 또는 RGB 0~255");}
                    }
                });
            }
            saved=new LinearLayout(Reader.this);saved.setOrientation(1);addView(saved);palette();
            update(free?inkColor():color(n),-1);
        }
        void type(boolean m){if(m!=marker){marker=m;size.setProgress(m?11:1);transparency.setProgress(m?64:0);}preview();}
        void preview(){
            decorate(mark,true,ink,marker);decorate(under,false,ink,!marker);
            sample.setBackgroundColor(ink);sample.setTextColor(Color.luminance(ink)>.36?Color.BLACK:Color.WHITE);
            paper.invalidate();
            sample.setText((free?"자유펜":marker?"형광펜":"밑줄")+"   ·   "+(free?String.format(Locale.US,"%.1f",weight()):String.valueOf((int)weight()))+"   ·   투명도 "+transparency.getProgress()+"%");
        }
        void update(int value,int skip){
            lock=true;valid=true;ink=value;
            String[] values={String.format(Locale.US,"#%06X",ink&0xffffff),""+Color.red(ink),""+Color.green(ink),""+Color.blue(ink)};
            for(int i=0;i<4;i++)if(i!=skip)fields[i].setText(values[i]);
            lock=false;preview();
        }
    }
    void configure(int n){
        Picker p=new Picker(n);ScrollView sc=new ScrollView(this);sc.addView(p);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("펜 "+(n+1)).setView(sc).setPositiveButton("저장",null).setNegativeButton("취소",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            if(!p.valid){msg("HEX 6자리 또는 RGB 0~255를 입력하세요.");return;}
            prefs.edit().putInt("c"+n,p.ink).putBoolean("h"+n,p.marker).putInt("w"+n,p.size.getProgress()+1).putInt("trans"+n,p.transparency.getProgress()).apply();select(n);dialog.dismiss();
        });
    }

    void refresh(){
        
        mode.setText(vertical?"세로 연속":"한 쪽씩");
        status.setText(total==0?"PDF 열기":(index+1)+" / "+total+" ("+percent(index+1,total)+"%)");
        slider.setMax(Math.max(0,total-1));slider.setProgress(index);
        if(doc!=null)prefs.edit().putInt(doc.toString(),index).apply();
    }
    void go(int n){
        sheet.stop();sheet.clearMove();sheet.zoom=ReadingScale.turn(vertical,sheet.zoom);sheet.dx=sheet.dy=0;
        index=Math.max(0,Math.min(total-1,n));refresh();sheet.invalidate();
    }
    void open(Uri u){
        if(opening)return;opening=true;msg("PDF 여는 중");
        worker.execute(()->{
            try{
                String filename=name(u);
                File local=prepare(u);
                String check=writable(u)?"자동 저장":"쓰기 권한 필요";
                try{String current=fingerprint(u);
                    if(!current.equals(prefs.getString("expected:"+u,""))){
                        local=latest(u,local,current);
                        if(!current.equals(prefs.getString("expected:"+u,"")))check="외부 변경 · 보관본";
                    }
                }catch(Exception offline){check="오프라인 · 보관본";}
                ArrayList<Mark> embedded=readPC(local);
                final String initial=check;
                PdfRenderer next=new PdfRenderer(ParcelFileDescriptor.open(local,ParcelFileDescriptor.MODE_READ_ONLY));
                int count=next.getPageCount();if(count<1){next.close();throw new IOException();}
                float[] r=new float[count];
                try(PdfRenderer.Page first=next.openPage(0)){Arrays.fill(r,(float)first.getHeight()/first.getWidth());}
                runOnUiThread(()->{
                    if(isDestroyed()){next.close();return;}
                    PdfRenderer old=pdf;if(old!=null)worker.execute(old::close);
                    prefs.edit().putLong("time:"+u,System.currentTimeMillis()).putInt("count:"+u,count).putString("name:"+u,filename==null?fallback(u.toString()):filename).apply();
                    atHome=false;if(library!=null){shell.removeView(library);library=null;}reader.setVisibility(View.VISIBLE);
                    sheet.details.evictAll();sheet.badTiles.clear();
                    clearText();sheet.stop();sheet.cache.evictAll();sheet.failed.clear();pdf=next;doc=u;ratios=r;total=count;
                    imported=embedded;undo.clear();marks.clear();for(String s:prefs.getString("marks:"+doc,"").split(";"))if(!s.isEmpty())marks.add(new Mark(s));
                    opening=false;select(-1);sheet.zoom=1;go(prefs.getInt(u.toString(),0));
                    statusFor(u,initial);
                    if(initial.contains("보관본"))msg(initial+"을 표시합니다.");
                    if(prefs.contains("pending:"+u))queue(u,300);
                });
            }catch(Exception ex){runOnUiThread(()->{opening=false;if(isDestroyed())return;if(doc==null&&!atHome)home();
                new AlertDialog.Builder(this).setTitle("파일을 다시 선택해 주세요").setMessage("접근 권한이 만료됐거나 파일이 이동했을 수 있어요. 같은 위치의 원본을 선택하면 기록을 이어갑니다.").setPositiveButton("PDF 선택",(d,i)->pick()).setNegativeButton("닫기",null).show();});}
        });
    }
    protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);if(!atHome&&doc!=null)b.putString("uri",doc.toString());}
    protected void onDestroy(){closeInkColors();clearText();textWorker.shutdown();sheet.stop();if(pdf!=null)worker.execute(pdf::close);worker.shutdown();super.onDestroy();}
    static class Groups {
        static boolean same(Mark a,Mark b){
            return a==b||(!a.group.isEmpty()&&a.page==b.page&&a.group.equals(b.group));
        }
        static Mark lineCopy(Mark m,String id){
            Mark out=new Mark(m.page,m.a,m.y,m.c,m.w,m.h);
            out.alpha=m.alpha;out.b=m.b;out.group=id;return out;
        }
        static void finish(ArrayList<Mark> prior,ArrayList<Mark> remaining,boolean whole){
            HashSet<Mark> kept=new HashSet<>(remaining);
            HashSet<String> erased=new HashSet<>();
            for(Mark m:prior)if(!kept.contains(m)&&!m.group.isEmpty())erased.add(m.group);
            if(erased.isEmpty())return;
            remaining.clear();
            String last="",id="";
            for(Mark m:prior){
                if(!kept.contains(m)){last="";continue;}
                if(!erased.contains(m.group)){remaining.add(m);last="";continue;}
                if(whole)continue;
                if(!last.equals(m.group))id=UUID.randomUUID().toString();
                last=m.group;remaining.add(lineCopy(m,id));
            }
        }
        static boolean inside(Mark m,float l,float top,float r,float bottom,float w,float h){
            if(m.note!=null)return false;
            float pad=m.w*w/1200f;
            if(m.ink==null)return Math.min(m.a,m.b)*w>=l&&Math.max(m.a,m.b)*w<=r&&m.y*h-pad>=top&&m.y*h+pad<=bottom;
            for(int i=0;i<m.ink.size();i+=2){
                float x=m.ink.get(i)*w,y=m.ink.get(i+1)*h;
                if(x-pad<l||x+pad>r||y-pad<top||y+pad>bottom)return false;
            }
            return true;
        }
        static float[] quads(List<Mark> list,int first,int end,float w,float h){
            float[] coords=new float[8*(end-first)];
            for(int i=first;i<end;i++){
                Mark m=list.get(i);
                float l=w*Math.min(m.a,m.b),r=w*Math.max(m.a,m.b),y=h*m.y,t=w*m.w/600;
                float a=m.h?y-t/2:y-5*t,b=m.h?y+t/2:y+t;
                float[] pts={l,a,r,a,l,b,r,b};System.arraycopy(pts,0,coords,(i-first)*8,8);
            }
            return coords;
        }
    }
    static class Mark{
        String group="";
        String note;ArrayList<Float> ink;
        int page,c,alpha;float w,a,b,y;boolean h;
        Mark(int p,float x,float row,int color,float width,boolean high){alpha=high?92:255;page=p;a=b=x;y=row;c=color;w=width;h=high;}
        Mark(String s){String[] t=s.split(",");page=Integer.parseInt(t[0]);a=Float.parseFloat(t[1]);b=Float.parseFloat(t[2]);y=Float.parseFloat(t[3]);c=Integer.parseInt(t[4]);w=Float.parseFloat(t[5]);String[] param=t[6].split(":");group=param.length>2?param[2]:"";h=Boolean.parseBoolean(param[0]);alpha=param.length>1?Integer.parseInt(param[1]):(h?92:255);
            if(t.length>7&&t[7].equals("N"))note=new String(android.util.Base64.decode(t[8],2),java.nio.charset.StandardCharsets.UTF_8);
            if(t.length>7&&t[7].equals("I")){ink=new ArrayList<>();for(int i=8;i<t.length;i++)ink.add(Float.parseFloat(t[i]));}
        }
        public String toString(){
            StringBuilder t=new StringBuilder(page+","+a+","+b+","+y+","+c+","+w+","+h+":"+alpha+":"+group);
            if(note!=null)t.append(",N,").append(android.util.Base64.encodeToString(note.getBytes(java.nio.charset.StandardCharsets.UTF_8),2));
            if(ink!=null){t.append(",I");for(float f:ink)t.append(',').append(f);}
            return t.append(';').toString();
        }
    }
    void save(){StringBuilder b=new StringBuilder();for(Mark m:marks)b.append(m);prefs.edit().putString("marks:"+doc,b.toString()).apply();queue(doc,2400);sheet.invalidate();}
    static class InkGeometry {
        static boolean inside(List<Float> poly,float x,float y){
            boolean in=false;
            for(int i=0,j=poly.size()-2;i<poly.size();j=i,i+=2){
                float ax=poly.get(j),ay=poly.get(j+1),bx=poly.get(i),by=poly.get(i+1);
                if((ay>y)!=(by>y)&&x<(bx-ax)*(y-ay)/(by-ay)+ax)in=!in;
            }
            return in;
        }
        static boolean enclosed(Mark m,List<Float> poly){
            if(m.ink==null||poly.size()<6)return false;
            for(int k=0;k<m.ink.size();k+=2){
                float x=m.ink.get(k),y=m.ink.get(k+1);
                if(!inside(poly,x,y))return false;
                if(k>0){
                    float a=m.ink.get(k-2),b=m.ink.get(k-1);
                    int steps=(int)Math.ceil(Math.hypot(x-a,y-b)*250);
                    for(int t=1;t<steps;t++)if(!inside(poly,a+(x-a)*t/steps,b+(y-b)*t/steps))return false;
                }
            }
            return true;
        }
        static Mark shift(Mark m,float x,float y){
            Mark n=new Mark(m.page,m.a+x,m.y+y,m.c,m.w,false);n.b=m.b+x;n.alpha=m.alpha;
            n.ink=new ArrayList<>(m.ink.size());
            for(int i=0;i<m.ink.size();i+=2){n.ink.add(m.ink.get(i)+x);n.ink.add(m.ink.get(i+1)+y);}
            return n;
        }
        static float clamp(float d,float lo,float hi){return Math.max(Math.min(0,-lo),Math.min(Math.max(0,1-hi),d));}
    }
    Button selectInk;
    int pickShape;
    final String[] shapes={"한 획","사각형","올가미"};
    void chooseShape(){
        new AlertDialog.Builder(this).setTitle("자유펜 선택").setSingleChoiceItems(shapes,pickShape,(d,i)->{
            pickShape=i;prefs.edit().putInt("pickShape",i).apply();selectInk.setText(shapes[i]+" 선택");select(10);d.dismiss();
            msg(i==0?"획을 누른 채 끌어 옮기세요.":"획을 둘러싼 뒤 점선 안을 끌어 옮기세요.");
        }).setNegativeButton("취소",null).show();
    }
    void scaleMenu(){
        if(total==0)return;
        String[] labels={"한 페이지 맞춤","폭 맞춤","50%","75%","100%","125%","150%","200%"};
        new AlertDialog.Builder(this).setTitle("배율 · "+Math.round(sheet.zoom*100)+"%").setItems(labels,(d,i)->{
            sheet.stop();sheet.clearMove();
            float pageFit=Math.min(1f,sheet.getHeight()/(sheet.getWidth()*ratios[index]));
            float[] values={vertical?pageFit:1,vertical?1:1/pageFit,.5f,.75f,1f,1.25f,1.5f,2f};
            sheet.zoom=ReadingScale.clamp(vertical,values[i]);sheet.dx=sheet.dy=0;sheet.bound();
        }).setNegativeButton("닫기",null).show();
    }
    class Sheet extends View{
        final ArrayList<Mark> chosen=new ArrayList<>();
        final ArrayList<Float> region=new ArrayList<>();
        final RectF extent=new RectF();
        int movingPage=-1,actionInk;
        float tx,ty;
        Mark held;
        final Runnable holdInk=()->{
            if(held==null||this.draft==null||active!=6||!marks.contains(held)||!isShown())return;
            chosen.clear();chosen.add(held);movingPage=held.page;draft=null;held=null;
            actionInk=1;boundsOfInk();performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);invalidate();
        };
        void cancelHold(){removeCallbacks(holdInk);held=null;}
        void clearMove(){cancelHold();chosen.clear();region.clear();tx=ty=0;actionInk=0;movingPage=-1;invalidate();}
        Mark inkNear(int page,RectF r,float x,float y){
            Mark hit=null;double best=Double.MAX_VALUE;
            for(int i=marks.size()-1;i>=0;i--){
                Mark m=marks.get(i);if(m.ink==null||m.page!=page)continue;
                for(int j=2;j<m.ink.size();j+=2){
                    double d=StrokeMath.distance(x-r.left,y-r.top,m.ink.get(j-2)*r.width(),m.ink.get(j-1)*r.height(),m.ink.get(j)*r.width(),m.ink.get(j+1)*r.height());
                    if(d<best&&d<=dp(7)+m.w*r.width()/1200){hit=m;best=d;}
                }
            }
            return hit;
        }
        void boundsOfInk(){
            extent.set(1,1,0,0);
            for(Mark m:chosen){
                float px=m.w/1200,py=px*target.width()/target.height();
                for(int i=0;i<m.ink.size();i+=2){
                    float x=m.ink.get(i),y=m.ink.get(i+1);
                    extent.left=Math.min(extent.left,x-px);extent.right=Math.max(extent.right,x+px);
                    extent.top=Math.min(extent.top,y-py);extent.bottom=Math.max(extent.bottom,y+py);
                }
            }
        }
        RectF screenBounds(RectF r){
            RectF b=new RectF(r.left+(extent.left+tx)*r.width(),r.top+(extent.top+ty)*r.height(),r.left+(extent.right+tx)*r.width(),r.top+(extent.bottom+ty)*r.height());
            b.inset(-dp(6),-dp(6));return b;
        }
        void beginInk(int page,float x,float y){
            if(page==movingPage&&!chosen.isEmpty()&&screenBounds(target).contains(x,y)){actionInk=1;return;}
            clearMove();movingPage=page;
            if(pickShape==0){
                Mark hit=inkNear(page,target,x,y);
                if(hit!=null){chosen.add(hit);boundsOfInk();actionInk=1;}else blocked=true;
            }else{
                actionInk=2;region.add((x-target.left)/target.width());region.add((y-target.top)/target.height());
            }
        }
        void track(float x,float y){
            if(actionInk==1){
                tx=InkGeometry.clamp((x-startX)/target.width(),extent.left,extent.right);
                ty=InkGeometry.clamp((y-startY)/target.height(),extent.top,extent.bottom);
            }else{
                float u=(x-target.left)/target.width(),v=(y-target.top)/target.height();
                int n=region.size();
                if(pickShape==1){
                    float a=region.get(0),b=region.get(1);region.clear();
                    Collections.addAll(region,a,b,u,b,u,v,a,v);
                }else if(Math.hypot((u-region.get(n-2))*target.width(),(v-region.get(n-1))*target.height())>=dp(2)){
                    region.add(u);region.add(v);
                }
            }
        }
        void finishInk(){
            if(actionInk==2){
                for(Mark m:marks)if(m.page==movingPage&&InkGeometry.enclosed(m,region))chosen.add(m);
                if(chosen.isEmpty())msg("안에 들어온 자유펜 획이 없습니다.");
            }else if(Math.hypot(tx*target.width(),ty*target.height())>dp(2)){
                ArrayList<Mark> prior=new ArrayList<>(marks);
                for(int i=0;i<chosen.size();i++){
                    Mark m=chosen.get(i);int pos=marks.indexOf(m);if(pos<0)continue;
                    Mark next=InkGeometry.shift(m,tx,ty);marks.set(pos,next);chosen.set(i,next);
                }
                remember(()->{marks.clear();marks.addAll(prior);});save();
            }
            region.clear();tx=ty=0;actionInk=0;
            if(active!=10)chosen.clear();
            if(!chosen.isEmpty())boundsOfInk();
            invalidate();
        }
        void drawChoice(Canvas c,int page,RectF r){
            if(page!=movingPage)return;
            Paint p=new Paint(3);p.setColor(0x221eac9c);
            Path border=new Path();
            if(actionInk==2&&region.size()>=4){
                for(int i=0;i<region.size();i+=2){
                    float x=r.left+region.get(i)*r.width(),y=r.top+region.get(i+1)*r.height();
                    if(i==0)border.moveTo(x,y);else border.lineTo(x,y);
                }
                border.close();
            }else if(!chosen.isEmpty())border.addRoundRect(screenBounds(r),dp(4),dp(4),Path.Direction.CW);
            else return;
            c.drawPath(border,p);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(2));p.setColor(0xff087f73);
            p.setPathEffect(new DashPathEffect(new float[]{dp(6),dp(4)},0));c.drawPath(border,p);
        }

        float zoom=1,dx,dy,startX,startY;
        int startIndex;
        boolean multi,pending;
        Mark draft;
        int penId; boolean stylus,blocked;
        GlyphLine.Glyph[] row;
        float textWidth,textHeight,originX;
        GlyphLine.Range selection;
        final ArrayList<Mark> pendingLines=new ArrayList<>();
        void updateLines(float x,float y){
            pendingLines.clear();
            for(float[] seg:selection.select((x-target.left)*textWidth/target.width(),(y-target.top)*textHeight/target.height())){
                float baseline=(seg[2]+(draft.h?-.42f:.16f)*seg[3])/textHeight;
                Mark mark=new Mark(draft.page,seg[0]/textWidth,baseline,draft.c,draft.w,draft.h);
                mark.b=seg[1]/textWidth;mark.alpha=draft.alpha;pendingLines.add(mark);
            }
        }
        void finishLines(){
            if(pendingLines.isEmpty())return;
            ArrayList<Mark> group=new ArrayList<>(pendingLines);
            if(group.size()>1){String id=UUID.randomUUID().toString();for(Mark m:group)m.group=id;}
            marks.addAll(group);remember(()->marks.removeAll(group));save();
        }

        boolean navigating(){return active<0||(penOnly&&!stylus);}
        RectF target;
        Paint paint=new Paint(3);
        GestureDetector drag;
        ScaleGestureDetector pinch;
        OverScroller fling;
        int last;
        Set<Integer> failed=new HashSet<>();
        android.util.LruCache<Integer,Bitmap> cache=new android.util.LruCache<Integer,Bitmap>(Math.max(32,Math.min(90,((ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryClass()/3))*1024){
            protected int sizeOf(Integer k,Bitmap b){return b.getByteCount()/1024;}
        };
        Sheet(){
            super(Reader.this);setBackgroundColor(0xffd6dfdf);fling=new OverScroller(getContext());
            pinch=new ScaleGestureDetector(getContext(),new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                public boolean onScale(ScaleGestureDetector d){
                    if(total==0)return true;
                    float z=ReadingScale.clamp(vertical,zoom*d.getScaleFactor());
                    dx+=(d.getFocusX()-getWidth()/2f-dx)*(1-z/zoom);
                    float origin=vertical?0:getHeight()/2f;
                    dy+=(d.getFocusY()-origin-dy)*(1-z/zoom);
                    zoom=z;bound();return true;
                }
            });pinch.setQuickScaleEnabled(false);
            drag=new GestureDetector(getContext(),new GestureDetector.SimpleOnGestureListener(){
                public boolean onDown(MotionEvent e){return true;}
                public boolean onDoubleTap(MotionEvent e){
                    if(total>0&&navigating()){if(zoom!=1){zoom=1;go(index);}else{zoom=2;dx=getWidth()/2f-e.getX();dy=2*dy-e.getY()+(vertical?0:getHeight()/2f);bound();}}return true;
                }
                public boolean onScroll(MotionEvent a,MotionEvent b,float x,float y){
                    if(!multi && draft==null && total>0){dx-=x;dy-=y;bound();}return true;
                }
                public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                    if(!multi&&draft==null&&vertical&&total>0){
                        last=0;fling.fling(0,0,0,(int)vy,0,0,-50000,50000);postInvalidateOnAnimation();
                    }return true;
                }
            });drag.setIsLongpressEnabled(false);
        }
        boolean sideErase,waitLift;
        Mark justWritten;
        int sweepMode(){return sideErase?0:eraseMode;}
        boolean wantsSide(MotionEvent e){
            return penOnly&&active==6&&stylus&&total>0&&
                (e.getButtonState()&(MotionEvent.BUTTON_STYLUS_PRIMARY|MotionEvent.BUTTON_SECONDARY))!=0;
        }
        void startSide(float x,float y){
            cancelHold();
            if(draft!=null&&draft.ink!=null&&draft.ink.size()>=4){
                justWritten=draft;append(justWritten);
            }
            draft=null;sideErase=true;beforeRub=new ArrayList<>(marks);
            ex=x;ey=y;outline(inkBtn,false);outline(rubber,true);rubber.setText("획 지우개");
            sweep(x,y);
        }
        void releaseSide(){
            sideErase=false;justWritten=null;rubber.setText(erasers[eraseMode]);
            outline(rubber,active==8);outline(inkBtn,active==6);
        }
        ArrayList<Mark> beforeRub;
        float ex,ey;
        RectF boxBounds(){return new RectF(Math.min(startX,ex),Math.min(startY,ey),Math.max(startX,ex),Math.max(startY,ey));}
        void removeBox(){
            RectF selection=boxBounds();float top=dy;
            for(int i=index;i<total&&top<getHeight();i++){
                RectF r=box(i,top);
                for(int j=marks.size()-1;j>=0;j--){
                    Mark m=marks.get(j);
                    if(m.page==i&&Groups.inside(m,selection.left-r.left,selection.top-r.top,selection.right-r.left,selection.bottom-r.top,r.width(),r.height()))marks.remove(j);
                }
                if(!vertical)break;top+=step(i);
            }
        }
        void sweep(float x,float y){
            if(sweepMode()==2){ex=x;ey=y;invalidate();return;}
            float top=dy;
            for(int page=index;page<total&&top<getHeight();page++){
                RectF r=box(page,top);
                if(Math.max(ey,y)>=r.top&&Math.min(ey,y)<=r.bottom){
                    for(int k=marks.size()-1;k>=0;k--){
                        Mark m=marks.get(k);if(m==justWritten||m.page!=page||m.note!=null)continue;
                        float radius=dp(8)+m.w*r.width()/1200;
                        float x0=ex-r.left,y0=ey-r.top,x1=x-r.left,y1=y-r.top;
                        boolean hit=false;
                        if(m.ink==null)hit=StrokeMath.touches(x0,y0,x1,y1,m.a*r.width(),m.y*r.height(),m.b*r.width(),m.y*r.height(),radius);
                        else for(int i=2;i<m.ink.size();i+=2){
                            if(StrokeMath.touches(x0,y0,x1,y1,m.ink.get(i-2)*r.width(),m.ink.get(i-1)*r.height(),m.ink.get(i)*r.width(),m.ink.get(i+1)*r.height(),radius)){hit=true;break;}
                        }
                        if(hit)marks.remove(k);
                    }
                }
                if(!vertical)break;
                top+=step(page);
            }
            ex=x;ey=y;invalidate();
        }
        void endSweep(boolean cancel){
            if(beforeRub==null)return;
            ArrayList<Mark> prior=beforeRub;beforeRub=null;
            if(!cancel&&sweepMode()==2)removeBox();
            if(!cancel)Groups.finish(prior,marks,sweepMode()==1);
            if(sideErase)releaseSide();if(prior.size()!=marks.size()){
                Runnable restore=()->{marks.clear();marks.addAll(prior);};
                if(cancel)restore.run();else{remember(restore);save();}
            }
            invalidate();
        }
        void stop(){cancelHold();if(actionInk!=0)clearMove();endSweep(true);fling.forceFinished(true);draft=null;}

        public void computeScroll(){if(fling.computeScrollOffset()){int y=fling.getCurrY();dy+=y-last;last=y;bound();postInvalidateOnAnimation();}}
        float width(){return zoom*(vertical?getWidth():Math.min(getWidth(),getHeight()/ratios[index]));}
        float step(int i){return width()*ratios[i]+dp(10);}
        void bound(){
            if(total==0)return;
            float mx=Math.max(0,(width()-getWidth())/2);
            dx=Math.max(-mx,Math.min(mx,dx));
            int old=index;
            if(vertical){
                while(dy<=-step(index)&&index+1<total)dy+=step(index++);
                while(dy>0&&index>0)dy-=step(--index);
                dy=Math.min(0,dy);
                if(index==total-1)dy=Math.max(dy,Math.min(0,getHeight()-width()*ratios[index]));
            }else{
                float my=Math.max(0,(width()*ratios[index]-getHeight())/2);
                dy=Math.max(-my,Math.min(my,dy));
            }
            if(index!=old)refresh();invalidate();
        }
        RectF box(int i,float top){
            float w=width(),x=(getWidth()-w)/2+dx,h=w*ratios[i];
            if(!vertical)top+=(getHeight()-h)/2;
            return new RectF(x,top,x+w,top+h);
        }
        public boolean onTouchEvent(MotionEvent e){
            int act=e.getActionMasked();float x=e.getX(),y=e.getY();
            if(act==0){
                stop();waitLift=false;blocked=false;row=null;selection=null;pendingLines.clear();penId=e.getPointerId(0);stylus=e.getToolType(0)==MotionEvent.TOOL_TYPE_STYLUS;
                multi=false;startX=x;startY=y;startIndex=index;
                if(wantsSide(e)){startSide(x,y);return true;}else if(!navigating()&&total>0&&active==8){beforeRub=new ArrayList<>(marks);ex=x;ey=y;}
                else if(!navigating()&&total>0){
                    float top=dy;
                    for(int i=index;i<total&&top<getHeight();i++){
                        RectF r=box(i,top);
                        if(r.contains(x,y)&&cache.get(i)!=null){
                            target=r;
                            originX=(x-r.left)/r.width();
                            float lineY=(y-r.top)/r.height();
                            if(active==10){beginInk(i,x,y);break;}
                            if(active==9){
                                blocked=true;Mark best=null;float nearest=Float.MAX_VALUE;
                                for(int k=marks.size()-1;k>=0;k--){
                                    Mark m=marks.get(k);if(m.page!=i||m.ink!=null||m.note!=null)continue;
                                    float dist=(float)StrokeMath.distance(x-r.left,y-r.top,m.a*r.width(),m.y*r.height(),m.b*r.width(),m.y*r.height());
                                    if(dist<nearest&&dist<dp(8)+m.w*r.width()/1200){best=m;nearest=dist;}
                                }
                                if(best!=null)changeColor(best);else msg("직접 표시한 형광펜이나 밑줄을 눌러 주세요.");
                                break;
                            }
                            if(active==7){
                                Mark hit=null;
                                for(Mark m:marks)if(m.page==i&&m.note!=null&&Math.hypot((originX-m.a)*r.width(),(lineY-m.y)*r.height())<dp(24))hit=m;
                                if(hit==null)for(Mark m:imported)if(m.page==i&&m.note!=null&&Math.hypot((originX-m.a)*r.width(),(lineY-m.y)*r.height())<dp(24)){
                                    blocked=true;new AlertDialog.Builder(Reader.this).setTitle("PDF 메모").setMessage(m.note).setPositiveButton("닫기",null).show();return true;
                                }
                                if(hit==null){hit=new Mark(i,originX,lineY,0xffffbb33,1,false);hit.note="";}
                                blocked=true;editNote(hit);break;
                            }
                            if(active==6){
                                if(penOnly&&stylus){held=inkNear(i,r,x,y);if(held!=null)postDelayed(holdInk,480);}
                                draft=new Mark(i,originX,lineY,inkColor(),inkSize(),false);draft.alpha=opacity(6);
                                draft.ink=new ArrayList<>();draft.ink.add(originX);draft.ink.add(lineY);break;
                            }
                            if(snap){
                                GlyphLine data=pages.get(i);
                                blocked=true;
                                if(data==null){extract(i);msg("글자 분석 중입니다. 잠시 후 다시 그으세요.");break;}
                                if(data.error!=null){msg("글자 분석 실패 · "+data.error+" · 글자 맞춤을 길게 눌러 재시도하세요.");break;}
                                if(data.all.isEmpty()){msg("읽을 수 있는 글자가 없습니다. 자유선으로 전환하세요.");break;}
                                textWidth=data.width;
                                row=data.hit(originX*data.width,lineY*data.height);
                                if(row==null)break;
                                selection=data.range(row,originX*textWidth);textHeight=data.height;GlyphLine.Glyph g=row[row.length/2];
                                lineY=(g.y+(high(active)?-.42f*g.h:.16f*g.h))/data.height;
                                blocked=false;
                            }
                            draft=new Mark(i,originX,lineY,color(active),Reader.this.width(active),high(active));draft.alpha=opacity(active);break;
                        }
                        if(!vertical)break;top+=step(i);
                    }
                }
            }
            if(waitLift)return true;
            if(act==MotionEvent.ACTION_MOVE&&stylus&&active==6&&actionInk==0){
                int pos=e.findPointerIndex(penId);
                if(sideErase&&!wantsSide(e)){
                    endSweep(false);waitLift=true;return true;
                }
                if(!sideErase&&pos>=0&&wantsSide(e)&&!multi){
                    startSide(e.getX(pos),e.getY(pos));return true;
                }
            }
            if(held!=null&&(act==1||act==3||Math.hypot(x-startX,y-startY)>dp(5)))cancelHold();
            if(actionInk!=0){
                int pointer=e.findPointerIndex(penId);
                if(pointer<0||act==MotionEvent.ACTION_CANCEL||(!stylus&&e.getPointerCount()>1)){
                    clearMove();blocked=true;multi=true;return true;
                }
                for(int k=0;k<e.getHistorySize();k++)track(e.getHistoricalX(pointer,k),e.getHistoricalY(pointer,k));
                track(e.getX(pointer),e.getY(pointer));
                if(act==1||(act==MotionEvent.ACTION_POINTER_UP&&pointer==e.getActionIndex())){
                    finishInk();blocked=true;
                }
                invalidate();return true;
            }
            if(beforeRub!=null){
                int p=e.findPointerIndex(penId);
                if(act==MotionEvent.ACTION_CANCEL||p<0||(!stylus&&e.getPointerCount()>1)){
                    endSweep(true);blocked=true;multi=true;return true;
                }
                for(int j=0;j<e.getHistorySize();j++)sweep(e.getHistoricalX(p,j),e.getHistoricalY(p,j));
                sweep(e.getX(p),e.getY(p));
                if(act==MotionEvent.ACTION_UP||(act==MotionEvent.ACTION_POINTER_UP&&p==e.getActionIndex())){
                    endSweep(false);blocked=true;
                }
                return true;
            }

            if(blocked&&e.getPointerCount()==1)return true;
            if(penOnly&&stylus&&draft!=null&&act!=MotionEvent.ACTION_CANCEL){
                int p=e.findPointerIndex(penId);
                if(p<0)return true;
                x=e.getX(p);y=e.getY(p);
                if(act==MotionEvent.ACTION_POINTER_UP&&e.getActionIndex()==p)act=1;
            }else if(e.getPointerCount()>1){multi=true;draft=null;invalidate();}
            if(!(penOnly&&stylus&&draft!=null)){pinch.onTouchEvent(e);drag.onTouchEvent(e);if(act==1)invalidate();}
            if(act==MotionEvent.ACTION_CANCEL){draft=null;invalidate();return true;}
            if(draft!=null){
                if(draft.ink!=null){
                    int k=Math.max(0,e.findPointerIndex(penId));
                    for(int h=0;h<=e.getHistorySize();h++){
                        float px=h==e.getHistorySize()?x:e.getHistoricalX(k,h),py=h==e.getHistorySize()?y:e.getHistoricalY(k,h);
                        draft.ink.add(Math.max(0f,Math.min(1f,(px-target.left)/target.width())));
                        draft.ink.add(Math.max(0f,Math.min(1f,(py-target.top)/target.height())));
                    }
                    if(act==1){append(draft);draft=null;}
                    invalidate();return true;
                }
                draft.b=Math.max(0,Math.min(1,(x-target.left)/target.width()));
                if(selection!=null)updateLines(x,y);
                if(act==1){
                    if(selection!=null){if(Math.hypot(x-startX,y-startY)>dp(3))finishLines();}else if(Math.abs(x-startX)>dp(3)&&draft.a!=draft.b){append(draft);}
                    draft=null;
                }invalidate();
            }else if(act==1&&!multi){
                if(total==0)pick();
                else if(!vertical&&navigating()&&ReadingScale.swipe(zoom)&&Math.abs(x-startX)>Math.max(dp(42),Math.abs(y-startY)))go(startIndex+(x<startX?1:-1));
            }
            return true;
        }
        final android.util.LruCache<String,Bitmap> details=new android.util.LruCache<>(20);
        final Set<String> badTiles=new HashSet<>();
        boolean drawingTile;
        void detail(Canvas canvas,int i,RectF r,Bitmap base){
            if(r.width()<=base.getWidth()*1.04f||isDestroyed()||atHome)return;
            int w=Math.round(r.width()),h=Math.round(r.height());
            final int step=Math.max(768,(Math.max(getWidth(),getHeight())+3)/4);
            for(int y=Math.max(0,(int)(-r.top)/step*step);y<h&&y+r.top<getHeight();y+=step){
                for(int x=Math.max(0,(int)(-r.left)/step*step);x<w&&x+r.left<getWidth();x+=step){
                    String key=i+"/"+w+"/"+h+"/"+x+"/"+y;
                    Bitmap tile=details.get(key);
                    if(tile!=null){canvas.drawBitmap(tile,r.left+x,r.top+y,paint);continue;}
                    if(drawingTile||pending||pinch.isInProgress()||!fling.isFinished()||badTiles.contains(key))continue;
                    drawingTile=true;
                    final int left=x,top=y;
                    PdfRenderer owner=pdf;
                    worker.execute(()->{
                        try(PdfRenderer.Page p=owner.openPage(i)){
                            Bitmap b=Bitmap.createBitmap(Math.min(step,w-left),Math.min(step,h-top),Bitmap.Config.ARGB_8888);
                            b.eraseColor(Color.WHITE);
                            Matrix m=new Matrix();m.setScale((float)w/p.getWidth(),(float)h/p.getHeight());m.postTranslate(-left,-top);
                            p.render(b,null,m,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            runOnUiThread(()->{drawingTile=false;if(owner==pdf&&!isDestroyed())details.put(key,b);invalidate();});
                        }catch(Exception|OutOfMemoryError e){
                            runOnUiThread(()->{drawingTile=false;if(owner==pdf)badTiles.add(key);invalidate();});
                        }
                    });
                }
            }
        }
        void render(int i){
            if(pending||failed.contains(i)||isDestroyed())return;
            pending=true;PdfRenderer owner=pdf;
            worker.execute(()->{
                try(PdfRenderer.Page page=owner.openPage(i)){
                    float ratio=(float)page.getHeight()/page.getWidth();
                    int w=(int)Math.min(2400,Math.min(3900/ratio,Math.sqrt(Math.min(3200000,cache.maxSize()*1024f/24)/ratio)));
                    Bitmap b=Bitmap.createBitmap(Math.max(1,w),Math.max(1,(int)(w*ratio)),Bitmap.Config.ARGB_8888);
                    b.eraseColor(Color.WHITE);page.render(b,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    runOnUiThread(()->{pending=false;if(owner==pdf&&!isDestroyed()){ratios[i]=ratio;cache.put(i,b);}invalidate();});
                }catch(Exception|OutOfMemoryError ex){runOnUiThread(()->{pending=false;if(owner==pdf)failed.add(i);invalidate();});}
            });
        }
        final PorterDuffXfermode multiply=new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY);
        void drawMark(Canvas c,Mark m,RectF r){
            if(m.note!=null){
                float x=r.left+m.a*r.width(),y=r.top+m.y*r.height();
                paint.setColor(0xffffbd32);c.drawCircle(x,y,dp(12),paint);
                paint.setColor(0xff553713);paint.setTextSize(dp(16));paint.setTextAlign(Paint.Align.CENTER);c.drawText("≡",x,y+dp(5),paint);return;
            }
            if(m.ink!=null){
                Path path=new Path();path.moveTo(r.left+m.a*r.width(),r.top+m.y*r.height());
                for(int j=2;j<m.ink.size();j+=2)path.lineTo(r.left+m.ink.get(j)*r.width(),r.top+m.ink.get(j+1)*r.height());
                Paint p=new Paint(3);p.setStrokeWidth(m.w*r.width()/600);p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeCap(Paint.Cap.ROUND);p.setColor(m.c);p.setAlpha(m.alpha);p.setStyle(Paint.Style.STROKE);c.drawPath(path,p);return;
            }
            paint.setColor(m.c);paint.setAlpha(m.alpha);paint.setStrokeWidth(m.w*r.width()/600);
            float y=r.top+m.y*r.height();
            if(m.h){paint.setColor(StrokeMath.tint(m.c,m.alpha));paint.setXfermode(multiply);}
            c.drawLine(r.left+m.a*r.width(),y,r.left+m.b*r.width(),y,paint);
            if(m.h)paint.setXfermode(null);
        }
        void hint(Canvas c,String s,float y){
            paint.setColor(0xff145653);paint.setTextSize(dp(17));paint.setTextAlign(Paint.Align.CENTER);c.drawText(s,getWidth()/2f,y,paint);
        }
        protected void onDraw(Canvas c){
            if(total==0){hint(c,"FoliaNote   ·   눌러서 PDF 열기",getHeight()/2f);hint(c,"펜을 길게 눌러 설정하세요",getHeight()/2f+dp(38));return;}
            float top=dy;
            for(int i=index;i<total&&top<getHeight();i++){
                RectF r=box(i,top);Bitmap b=cache.get(i);
                paint.setColor(Color.WHITE);c.drawRect(r,paint);
                if(b==null){render(i);hint(c,failed.contains(i)?"페이지 열기 실패":"불러오는 중…",Math.min(getHeight()/2f+Math.max(0,top),r.centerY()));}
                else{
                    if(snap&&i-index<3)extract(i);c.drawBitmap(b,null,r,paint);c.save();c.clipRect(r);detail(c,i,r,b);
                    if(preview&&snap){
                        GlyphLine g=pages.get(i);
                        if(g!=null){
                            paint.setColor(0x503788ed);
                            float sx=r.width()/g.width,sy=r.height()/g.height;
                            for(GlyphLine.Glyph ch:g.all)c.drawRect(r.left+ch.x*sx,r.top+(ch.y-ch.h)*sy,r.left+ch.end*sx,r.top+(ch.y+.23f*ch.h)*sy,paint);
                        }
                    }
                    for(Mark m:imported)if(m.page==i)drawMark(c,m,r);
                    for(Mark m:marks)if(m.page==i){
                        if(actionInk==1&&chosen.contains(m)){c.save();c.translate(tx*r.width(),ty*r.height());drawMark(c,m,r);c.restore();}
                        else drawMark(c,m,r);
                    }
                    drawChoice(c,i,r);
                    if(draft!=null&&draft.page==i){if(selection==null)drawMark(c,draft,r);else for(Mark previewLine:pendingLines)drawMark(c,previewLine,r);}
                    c.restore();
                }
                if(!vertical)break;top+=step(i);
            }
            if(beforeRub!=null){
                if(sweepMode()==2){
                    RectF bounds=boxBounds();Paint fill=new Paint(3);fill.setColor(0x33239287);c.drawRect(bounds,fill);
                    fill.setColor(0xff14736d);fill.setStyle(Paint.Style.STROKE);fill.setStrokeWidth(dp(2));fill.setPathEffect(new DashPathEffect(new float[]{dp(6),dp(4)},0));c.drawRect(bounds,fill);return;
                }
                Paint ring=new Paint(3);ring.setColor(0x66ffffff);c.drawCircle(ex,ey,dp(8),ring);
                ring.setStyle(Paint.Style.STROKE);ring.setStrokeWidth(dp(1));ring.setColor(0xff14736d);c.drawCircle(ex,ey,dp(8),ring);
            }
        }
    }
    void compose(File file,ArrayList<Mark> copy,OutputStream out,boolean auto)throws Exception{
                PDFBoxResourceLoader.init(getApplicationContext());
                try(PDDocument d=PDDocument.load(file)){
                    if(auto&&(d.isEncrypted()||!d.getSignatureDictionaries().isEmpty()))throw new IOException("protected");
                    if(!d.getCurrentAccessPermission().canModifyAnnotations())throw new IOException();
                    if(!auto)fixInk(d);
                    for(int first=0,end;first<copy.size();first=end){
                        Mark m=copy.get(first);end=first+1;
                        while(end<copy.size()&&Groups.same(m,copy.get(end)))end++;
                        PDPage page=d.getPage(m.page);
                        PDRectangle box=page.getCropBox();
                        int rot=(page.getRotation()%360+360)%360;
                        float w=rot%180==0?box.getWidth():box.getHeight();
                        float h=rot%180==0?box.getHeight():box.getWidth();
                        float t=w*m.w/600;
                        float[] q=Groups.quads(copy,first,end,w,h);
                        if(m.ink!=null){
                            q=new float[m.ink.size()];
                            for(int j=0;j<q.length;j+=2){q[j]=m.ink.get(j)*w;q[j+1]=m.ink.get(j+1)*h;}
                        }
                        float minX=Float.MAX_VALUE,minY=minX,maxX=-minX,maxY=-minX;
                        for(int j=0;j<q.length;j+=2){
                            float a=q[j],b=q[j+1];
                            float x=box.getLowerLeftX()+(rot==0?a:rot==90?b:rot==180?w-a:h-b);
                            float v=box.getLowerLeftY()+(rot==0?h-b:rot==90?a:rot==180?b:w-a);
                            q[j]=x;q[j+1]=v;minX=Math.min(x,minX);minY=Math.min(v,minY);maxX=Math.max(x,maxX);maxY=Math.max(v,maxY);
                        }
                        if(m.note!=null){
                            PDAnnotationText a=new PDAnnotationText();a.setName("Comment");a.setContents(m.note);a.setTitlePopup("FoliaNote");
                            a.setRectangle(new PDRectangle((q[0]+q[4])/2-9,(q[1]+q[5])/2-9,18,18));a.setPrinted(true);
                            a.setColor(new PDColor(new float[]{1,.72f,.2f},PDDeviceRGB.INSTANCE));
                            page.getAnnotations().add(a);a.constructAppearances(d);continue;
                        }
                        if(m.ink!=null){
                            PDAnnotationMarkup a=new PDAnnotationMarkup();
                            a.getCOSObject().setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE,"Ink");
                            a.setInkList(new float[][]{q});a.setRectangle(new PDRectangle(minX-t,minY-t,maxX-minX+2*t,maxY-minY+2*t));
                            a.setColor(new PDColor(new float[]{Color.red(m.c)/255f,Color.green(m.c)/255f,Color.blue(m.c)/255f},PDDeviceRGB.INSTANCE));
                            PDBorderStyleDictionary bs=new PDBorderStyleDictionary();bs.setWidth(t);a.setBorderStyle(bs);a.setConstantOpacity(m.alpha/255f);a.setPrinted(true);
                            page.getAnnotations().add(a);a.constructAppearances(d);continue;
                        }
                        PDAnnotationTextMarkup ann=new PDAnnotationTextMarkup(m.h?"Highlight":"Underline");
                        ann.setQuadPoints(q);ann.setRectangle(new PDRectangle(minX,minY,maxX-minX,maxY-minY));
                        ann.setColor(new PDColor(new float[]{Color.red(m.c)/255f,Color.green(m.c)/255f,Color.blue(m.c)/255f},PDDeviceRGB.INSTANCE));
                        ann.setConstantOpacity(m.alpha/255f);ann.setPrinted(true);
                        PDBorderStyleDictionary style=new PDBorderStyleDictionary();style.setWidth(m.h?1:t);ann.setBorderStyle(style);
                        page.getAnnotations().add(ann);ann.constructAppearances(d);
                    }
                    d.save(out);
                }

    }
    void export(Uri dest){
        Uri src=doc;
        if(dest.equals(src)){msg("다른 파일 이름을 선택하세요.");return;}
        ArrayList<Mark> copy=new ArrayList<>();for(Mark m:marks)copy.add(m.ink==null&&m.note==null?Groups.lineCopy(m,m.group):m);
        msg("PDF 만드는 중");
        worker.execute(()->{
            try{
                try(OutputStream out=getContentResolver().openOutputStream(dest,"wt")){compose(base(src),copy,out,false);}
                runOnUiThread(()->msg("주석 PDF를 내보냈습니다."));
            }catch(Exception|LinkageError|OutOfMemoryError ex){android.util.Log.e("FoliaNote","export",ex);runOnUiThread(()->msg("내보내기 실패 · 앱의 표시는 보관됩니다."));}
        });
    }
}
