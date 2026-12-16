param(
    [string]$Sdk=$env:ANDROID_HOME,
    [string]$Jdk=$env:JAVA_HOME,
    [string]$Platform,
    [string]$Tools,
    [switch]$Release
)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
if(!$Platform){$Platform=Join-Path $Sdk 'platforms/android-35'}
if(!$Tools){$Tools=Join-Path $Sdk 'build-tools/35.0.0'}
$Tools=(Resolve-Path $Tools).Path
$android=(Resolve-Path "$Platform/android.jar").Path
$env:Path="$Jdk/bin;$Tools;$env:Path"
function Run-Step($exe){
    & $exe @args
    if($LASTEXITCODE){throw "$exe failed ($LASTEXITCODE)"}
}
New-Item -Force -Type Directory .tools,build | Out-Null
function Get-Dependency($path,$sha){
    $dest=".tools/$(Split-Path $path -Leaf)"
    if(!(Test-Path $dest)){Invoke-WebRequest "https://repo.maven.apache.org/maven2/$path" -OutFile $dest}
    if((Get-FileHash $dest).Hash -ne $sha){throw "Unexpected SHA-256 for $dest"}
    (Resolve-Path $dest).Path
}
$pdf=Get-Dependency 'com/tom-roush/pdfbox-android/2.0.27.0/pdfbox-android-2.0.27.0.aar' '30277F879CFD571DB2A137582C95516A0D4EA6778E945519BC58CA93D57D88C7'
$itext=Get-Dependency 'com/itextpdf/itextg/5.5.10/itextg-5.5.10.jar' '20EB3AF093E3B1A5D2A2F507BE2F38791D171F6BCFD4710AB036BBB120A225C5'
$b=(New-Item -Type Directory (Join-Path ([IO.Path]::GetTempPath()) ("FoliaNote-"+[guid]::NewGuid()))).FullName
New-Item -Type Directory "$b/classes","$b/gen","$b/tests","$b/assets/legal","$b/resources" | Out-Null
Push-Location $b
try {
    Run-Step jar xf $pdf classes.jar assets
    Set-Location resources
    $data=jar tf $itext | Where-Object {$_ -match '^com/.+\.(afm|html|lng|txt)$'}
    if(!$data){throw "No iText resources"}
    Run-Step jar xf $itext @data
} finally {Pop-Location}
Copy-Item LICENSE,THIRD_PARTY_NOTICES.md,notices/*.txt "$b/assets/legal"
Run-Step aapt2 compile --dir app/src/main/res -o "$b/res.zip"
Run-Step aapt2 link -I $android --manifest app/src/main/AndroidManifest.xml --java "$b/gen" -o "$b/raw.apk" "$b/res.zip"
$cp="$b/classes.jar;$itext"
$src=(Get-ChildItem app/src/main/java/*.java).FullName
Run-Step javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$Tools/core-lambda-stubs.jar;$android" -classpath $cp -d "$b/classes" "$b/gen/dev/folianote/reader/R.java" @src
$tests='GlyphTest','ScriptTest','MoveTest'
$testFiles=$tests|ForEach-Object {"app/src/test/$_.java"}
$testCP="$b/tests;$b/classes;$cp;$android"
Run-Step javac -encoding UTF-8 -classpath $testCP -d "$b/tests" @testFiles
foreach($test in $tests){Run-Step java -ea -classpath $testCP "dev.folianote.reader.$test"}
Run-Step jar cf "$b/code.jar" -C "$b/classes" .
Run-Step java -cp "$Tools/lib/d8.jar" com.android.tools.r8.D8 --min-api 28 --lib $android --output $b "$b/code.jar" "$b/classes.jar" $itext
Run-Step jar uf "$b/raw.apk" -C $b classes.dex -C $b assets -C "$b/resources" com
Run-Step zipalign -f 4 "$b/raw.apk" "$b/aligned.apk"
$kind=if($Release){'release'}else{'test'}
$key=".tools/$kind.p12"
$pass=".tools/$kind.pass"
if(!(Test-Path $key)){
    if($Release -and !$env:FOLIANOTE_NEW_KEY){throw 'Set up a release key first. See BUILD.md.'}
    if(!(Test-Path $pass)){
        [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))|Set-Content -Encoding ascii $pass
    }
    Run-Step keytool -genkeypair -keystore $key '-storepass:file' $pass -alias folianote -keyalg RSA -keysize 3072 -validity 12000 -dname "CN=FoliaNote $kind"
}
$apk="build/FoliaNote-1.0.1-$kind.apk"
Run-Step java -jar "$Tools/lib/apksigner.jar" sign --ks $key --ks-pass "file:$pass" --v4-signing-enabled false --out $apk "$b/aligned.apk"
Run-Step java -jar "$Tools/lib/apksigner.jar" verify --verbose $apk
$entries=jar tf $apk
foreach($item in 'assets/legal/LICENSE','assets/com/tom_roush/pdfbox/resources/glyphlist/glyphlist.txt','com/itextpdf/text/AGPL.txt'){
    if($entries -notcontains $item){throw "Missing $item"}
}
Get-FileHash $apk | Format-List
