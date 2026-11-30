# إعداد توقيع التحديثات المستمرة

حتى يستطيع Android تثبيت تحديث فوق النسخة الحالية، يجب أن تكون كل إصدارات APK موقعة **بنفس مفتاح التوقيع**. لا ترفع ملف keystore إلى مستودع GitHub.

1. أنشئ مفتاحاً مرة واحدة على جهازك باستخدام Java:

```cmd
keytool -genkeypair -v -keystore videotool-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias videotool
```

2. احتفظ بملف `videotool-release.jks` وكلمات المرور في مكان آمن ولا تفقدها.
3. حوّل الملف إلى Base64 في PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("videotool-release.jks"))
```

4. في GitHub افتح Settings ثم Secrets and variables ثم Actions وأضف Repository secrets التالية:
   - `ANDROID_KEYSTORE_BASE64`: ناتج أمر Base64
   - `ANDROID_KEY_ALIAS`: `videotool` (أو الاسم الذي اخترته)
   - `ANDROID_KEY_PASSWORD`: كلمة مرور المفتاح
   - `ANDROID_STORE_PASSWORD`: كلمة مرور ملف keystore

5. بعد إعداد الأسرار، ارفع المشروع وشغّل البناء. ثبّت أول APK من `VideoTool-light.apk` في Releases. إذا كانت لديك نسخة قديمة موقعة بمفتاح GitHub المؤقت، قد تحتاج إلى إزالتها قبل تثبيت أول نسخة موقعة بمفتاحك الدائم. بعد ذلك يمكن للتطبيق تنزيل الإصدارات الجديدة وفتح مثبت Android لتأكيد التحديث.

**مهم:** Android لا يسمح للتطبيقات العادية بتثبيت APK بصمت أو تجاوز موافقة المستخدم. التطبيق ينزّل التحديث تلقائياً بعد اختيار التحديث، ثم يعرض مثبت النظام لتأكيد التثبيت.
