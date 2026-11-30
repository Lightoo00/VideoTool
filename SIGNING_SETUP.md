# إعداد توقيع إصدار Release

يمكن تشغيل GitHub Actions بدون مفاتيح التوقيع: سيُبنى APK تجريبي (Debug) ويُنشر. لكن هذا الملف ليس إصداراً مناسباً لتحديثات المستخدمين الدائمة.

لنشر APK رسمي موقّع، أنشئ مفتاح توقيع مرة واحدة واحتفظ به بأمان:

1. أنشئ المفتاح باستخدام Java:
```cmd
keytool -genkeypair -v -keystore videotool-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias videotool
```
2. لا ترفع ملف `videotool-release.jks` إلى GitHub ولا ترسله لأحد.
3. في PowerShell حوّله إلى Base64:
```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("videotool-release.jks"))
```
4. في مستودع GitHub افتح **Settings → Secrets and variables → Actions → New repository secret**، وأضف هذه الأسرار الأربعة بالأسماء المطابقة تماماً:
   - `ANDROID_KEYSTORE_BASE64`: النص الناتج من أمر Base64
   - `ANDROID_KEY_ALIAS`: غالباً `videotool` إذا استخدمت الأمر أعلاه
   - `ANDROID_KEY_PASSWORD`: كلمة مرور المفتاح
   - `ANDROID_STORE_PASSWORD`: كلمة مرور ملف keystore
5. أعد تشغيل GitHub Actions. عند وجود الأسرار الأربعة سيُبنى `VideoTool-release.apk` الموقّع مع `VideoTool-debug.apk`.

**مهم جداً:** احتفظ بملف keystore وكلمات المرور بنسخة احتياطية آمنة. كل تحديث رسمي يجب أن يُوقّع بالمفتاح نفسه؛ فقدان المفتاح يمنع تحديث النسخ المثبتة بهذا التوقيع. إذا كانت النسخة السابقة موقّعة بمفتاح مختلف فقد تحتاج إلى إزالتها قبل تثبيت النسخة الجديدة.

Android سيطلب موافقة المستخدم عند تثبيت التحديث؛ لا يمكن للتطبيق العادي تجاوز هذا التأكيد.
