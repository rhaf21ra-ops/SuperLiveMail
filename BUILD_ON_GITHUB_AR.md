# بناء APK عبر GitHub Actions

1. أنشئ مستودعاً جديداً على https://github.com/new باسم `SuperLiveMail`.
2. ارفع محتويات هذا المجلد إلى جذر المستودع (يجب أن يظهر `settings.gradle.kts` و`app/` وملف `.github/` في الجذر).
3. افتح تبويب Actions في المستودع ووافق على تفعيل GitHub Actions إذا طُلب منك.
4. اختر `Build Android APK` ثم `Run workflow`، أو انتظر البناء التلقائي بعد رفع الملفات إلى main/master.
5. عند نجاح البناء، افتح نتيجة التشغيل ثم قسم Artifacts ونزّل `SuperLiveMail-debug-apk`.
6. فك ضغط الملف المنزّل لتحصل على `app-debug.apk`، ثم انقله إلى الهاتف وثبّته. قد تحتاج للسماح بالتثبيت من هذا المصدر.

ملاحظة: هذه نسخة Debug للتجربة فقط وليست إصدار Release موقّعاً بمفتاح نشر دائم.


## التوافق مع إصدارات أندرويد

- أقل إصدار: Android 8.0 (API 26).
- compileSdk و targetSdk: Android 17 (API 37) وفق إعدادات SDK الرسمية المتاحة حالياً.
- Android 18: لم يُعلن له SDK/API رسمي في مصادر Android Developers المتاحة وقت إعداد هذه النسخة؛ لذلك لا يمكن ضمانه مسبقاً. عند صدور SDK الرسمي سنحدّث compileSdk/targetSdk ونختبر التطبيق.
- التوافق النظري لا يغني عن الاختبار على أجهزة فعلية، خصوصاً خدمة Accessibility وعمليات تسجيل Microsoft.
