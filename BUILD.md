# Build FoliaNote on Windows

## Requirements

- PowerShell 7.4+, JDK 17, Android SDK Platform 35 and Build Tools 35.0.0
- JAVA_HOME and ANDROID_HOME pointing to those installations
- Maven Central access for the first build

Download the source archive for a release and extract it. Open PowerShell in the folder containing build.ps1.

~~~powershell
./build.ps1
~~~

The script verifies the SHA-256 of both PDF libraries, compiles the app, runs GlyphTest, ScriptTest and MoveTest, packages resources, generates a local test key and verifies the APK signature. Look for **build/FoliaNote-1.0.1-test.apk**. A build error stops the script. Check the final hash before using an existing file.

For custom SDK layouts use the -Jdk, -Platform and -Tools parameters. Platform must contain android.jar and Tools must contain aapt2, zipalign and lib/apksigner.jar.

## Signing your own fork

The default test build uses a different certificate from the published app. Use a separate emulator or device for tests. Android will not install it over a build signed with another key. Back up your work before uninstalling anything.

For an independent release, first change the package and source links for your fork. Set FOLIANOTE_NEW_KEY to 1 for the first -Release build only. Remove the variable after generating the key. Subsequent builds use ./build.ps1 -Release.

Keep .tools/release.p12 and .tools/release.pass private. Back them up securely and separately. The pass file is plain text. Do not share the working directory or include it in a source archive. Distribute only tracked files. Never publish a signing key.

## Source map

- Reader.java — library, drawing, gestures and file access
- GlyphLine.java and TextMap.java — text coordinates and line selection
- Pc.java — PDF annotation handling
- ReadingScale.java and StrokeMath.java — zoom and pen geometry
- app/src/test — standalone JVM checks. Some extra checks require a local PDF supplied as an argument. No user PDFs are bundled.
