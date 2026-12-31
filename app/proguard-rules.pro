# Names stay readable in crash reports; the source is public anyway.
-dontobfuscate

# Optional parts of commons-compress (Pack200, Zstandard, Brotli) that aren't in the app.
-dontwarn org.objectweb.asm.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.osgi.framework.**
