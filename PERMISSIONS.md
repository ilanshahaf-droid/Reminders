# סקירת הרשאות – סדר יום (v254)

| הרשאה | למה נדרשת | שימוש בקוד | החלטה |
|---|---|---|---|
| READ_CALENDAR / WRITE_CALENDAR | יומן: קריאה, יצירה ועדכון אירועים והצעות פגישה | CalRepo, DiaryUi | נשארת |
| POST_NOTIFICATIONS | התראות תזכורת | Notifier | נשארת |
| USE_FULL_SCREEN_INTENT | מסך תזכורת מלא כשהמכשיר נעול (אופציונלית, המשתמש מאשר בהגדרות מערכת) | Notifier.show | נשארת. התוכן במסך הנעילה מוסתר כברירת מחדל |
| SYSTEM_ALERT_WINDOW | באנר תזכורת מעל אפליקציות (אופציונלית, ניתנת רק ידנית) | AlertBanner, EventNotify | נשארת, ללא שימוש אם לא ניתנה |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | כפתור בהגדרות שמבקש פטור מחיסכון בסוללה כדי שהתראות לא יידחו | MainActivity | נשארת, מופעלת רק בלחיצת המשתמש |
| READ_SYNC_SETTINGS / WRITE_SYNC_SETTINGS | בדיקה והפעלה של סנכרון היומן של חשבון גוגל, כדי שאירועים יופיעו | MainActivity (getSyncAutomatically / setSyncAutomatically) | נשארות |
| RECEIVE_BOOT_COMPLETED | תזמון מחדש של תזכורות אחרי הפעלה | BootReceiver | נשארת |
| RECORD_AUDIO | הקלטה לתמלול | TranscribeUi | נשארת, מבוקשת בזמן השימוש |
| FOREGROUND_SERVICE + FOREGROUND_SERVICE_DATA_SYNC | שירות תמלול ארוך | Transcribe | נשארות |
| WAKE_LOCK | שמירת המכשיר ער בזמן תמלול | Transcribe | נשארת |
| VIBRATE | רטט תזכורת | Notifier | נשארת |
| INTERNET | סנכרון, Gemini, הורדת מודל | רבים | נשארת |

לא נמצאה הרשאה שאינה בשימוש, ולכן לא הוסרה אף אחת.
