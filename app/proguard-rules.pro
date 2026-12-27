# Angus Mail finds its IMAP store, stream provider and MIME handlers by class name (META-INF/services,
# javamail.providers, mailcap). A stripped class would only show up as a failed Pull at runtime, so keep all of it.
-keep class org.eclipse.angus.** { *; }
-keep class jakarta.mail.** { *; }
-keep class jakarta.activation.** { *; }

# Desktop-only parts of the mail library that do not exist on Android.
-dontwarn java.awt.**
-dontwarn java.beans.**
-dontwarn javax.security.sasl.**
-dontwarn javax.security.auth.callback.NameCallback
-dontwarn org.graalvm.nativeimage.**
