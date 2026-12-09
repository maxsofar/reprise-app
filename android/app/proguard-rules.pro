# R8 for release: shrinking and optimising is what makes Compose fast in a release build
# (unshrunk, every composable keeps its debug and inspection paths).

# Names stay as they are: stack traces stay readable, and the TV's Watch Next row keeps intents
# (with class names in them) that a previous version published.
-dontobfuscate

# SMB (smbj, with dcerpc for share lists) finds parts of itself by reflection: its event bus
# (MBassador) calls annotated handlers, and its security providers (Bouncy Castle) are looked up
# by name. Kept whole rather than risk a share that silently won't open.
-keep class com.hierynomus.** { *; }
-keep class com.rapid7.client.** { *; }
-keep class net.engio.mbassy.** { *; }
-keep class org.bouncycastle.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Optional parts of those libraries that Android doesn't have.
-dontwarn javax.el.**
-dontwarn javax.naming.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.**
-dontwarn com.sun.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassy.**
-dontwarn com.hierynomus.**
-dontwarn com.rapid7.client.**
