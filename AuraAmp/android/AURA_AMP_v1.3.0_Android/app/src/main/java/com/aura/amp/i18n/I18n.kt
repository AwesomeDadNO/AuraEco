package com.aura.amp.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * AuraAmp's translations. The app is written in English (default); [tr] gives the text in the selected
 * language (matching the 15-language Aura catalog), falling back to English otherwise.
 */
object I18n {
    /** The languages translated, in the order of every row in the tables. */
    val LANGUAGES = listOf("nb", "de", "fr", "es", "pt", "nl", "da", "sv", "pl", "ru", "uk", "ja", "ko", "zh")

    /** Reactive language code (`"en"` default). Reading inside Compose updates UI immediately. */
    var language: String by mutableStateOf("en")

    fun fromLocale(locale: Locale): String = when (val code = locale.language.lowercase(Locale.ROOT)) {
        "no", "nb", "nn" -> "nb"
        else -> code
    }

    internal val tables: Map<String, Array<String>> by lazy {
        val all = HashMap<String, Array<String>>()
        listOf(I18nPart1, I18nPart2, I18nPart3, I18nPart4, I18nPart5, I18nPart6, I18nUnifiedExtras).forEach { all.putAll(it) }
        all
    }

    fun text(english: String): String {
        val index = LANGUAGES.indexOf(language)
        if (index < 0) return english
        return tables[english]?.getOrNull(index)?.takeIf { it.isNotBlank() } ?: english
    }
}

private val I18nUnifiedExtras: Map<String, Array<String>> = mapOf(
    "Language" to r("Språk", "Sprache", "Langue", "Idioma", "Idioma", "Taal", "Sprog", "Språk", "Język", "Язык", "Мова", "言語", "언어", "语言"),
    "App language." to r("App-språk.", "App-Sprache.", "Langue de l'application.", "Idioma de la aplicación.", "Idioma da aplicação.", "App-taal.", "App-sprog.", "App-språk.", "Język aplikacji.", "Язык приложения.", "Мова застосунку.", "アプリの言語。", "앱 언어.", "应用语言。"),
    "AuraConnect & AuraSync" to r("AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect & AuraSync", "AuraConnect и AuraSync", "AuraConnect і AuraSync", "AuraConnect & AuraSync", "AuraConnect 및 AuraSync", "AuraConnect 与 AuraSync"),
    "One-time pairing for encrypted sync, casting, and remote control." to r("Engangsparing for kryptert synk, casting og fjernkontroll.", "Einmalige Kopplung für verschlüsselten Sync, Casting und Fernbedienung.", "Jumelage unique pour la synchro chiffrée, la diffusion et la télécommande.", "Emparejamiento único para sincronización cifrada, envío y control remoto.", "Emparelhamento único para sincronização encriptada, transmissão e controlo remoto.", "Eenmalige koppeling voor versleutelde synchronisatie, casten en afstandsbediening.", "Engangsparring til krypteret synk, casting og fjernbetjening.", "Engångsparning för krypterad synk, casting och fjärrkontroll.", "Jednorazowe parowanie dla szyfrowanej synchronizacji, przesyłania i pilota.", "Однократное сопряжение для шифрованной синхронизации, трансляции и пульта.", "Одноразове сполучення для шифрованої синхронізації, трансляції та пульта.", "暗号化同期・キャスト・リモコンのための一度限りのペアリング。", "암호화된 동기화, 캐스팅 및 리모컨을 위한 일회성 페어링.", "一次配对即可用于加密同步、投屏和遥控。"),
    "System Backup" to r("Systembackup", "System-Backup", "Sauvegarde système", "Copia del sistema", "Backup do sistema", "Systeemback-up", "Systembackup", "Systemsäkerhetskopia", "Kopia systemu", "Резервная копия", "Резервна копія", "システムバックアップ", "시스템 백업", "系统备份"),
    "System backup saved." to r("Systembackup lagret.", "System-Backup gespeichert.", "Sauvegarde système enregistrée.", "Copia del sistema guardada.", "Backup do sistema guardado.", "Systeemback-up opgeslagen.", "Systembackup gemt.", "Systemsäkerhetskopia sparad.", "Kopia systemu zapisana.", "Резервная копия сохранена.", "Резервну копію збережено.", "システムバックアップを保存しました。", "시스템 백업이 저장되었습니다.", "系统备份已保存。"),
    "Transfer from…" to r("Overfør fra…", "Übertragen von…", "Transférer depuis…", "Transferir desde…", "Transferir de…", "Overzetten van…", "Overfør fra…", "Överför från…", "Przenieś z…", "Перенести из…", "Перенести з…", "転送元…", "다음에서 전송…", "从以下位置传输…"),
    "Import profile, credentials, and settings from another Aura app or device." to r("Importer profil, nøkler og innstillinger fra en annen Aura-app eller enhet.", "Importiere Profil, Zugangsdaten und Einstellungen von einer anderen Aura-App oder einem Gerät.", "Importez profil, identifiants et paramètres depuis une autre app ou un appareil Aura.", "Importa perfil, credenciales y ajustes desde otra app o dispositivo Aura.", "Importe perfil, credenciais e definições de outra app ou dispositivo Aura.", "Importeer profiel, inloggegevens en instellingen van een andere Aura-app of apparaat.", "Importer profil, nøgler og indstillinger fra en anden Aura-app eller enhed.", "Importera profil, nycklar och inställningar från en annan Aura-app eller enhet.", "Importuj profil, dane i ustawienia z innej aplikacji lub urządzenia Aura.", "Импортируйте профиль, ключи и настройки из другого приложения или устройства Aura.", "Імпортуйте профіль, ключі та налаштування з іншого застосунку або пристрою Aura.", "他の Aura アプリまたはデバイスからプロフィール、認証情報、設定をインポートします。", "다른 Aura 앱 또는 기기에서 프로필, 자격 증명 및 설정을 가져옵니다.", "从其他 Aura 应用或设备导入配置文件、凭据和设置。"),
    "Transfer from %s" to r("Overfør fra %s", "Übertragen von %s", "Transférer depuis %s", "Transferir desde %s", "Transferir de %s", "Overzetten van %s", "Overfør fra %s", "Överför från %s", "Przenieś z %s", "Перенести из %s", "Перенести з %s", "%s から転送", "%s에서 전송", "从 %s 传输"),
    "Transfer complete!" to r("Overføring fullført!", "Übertragung abgeschlossen!", "Transfert terminé !", "¡Transferencia completada!", "Transferência concluída!", "Overdracht voltooid!", "Overførsel fuldført!", "Överföring klar!", "Przenoszenie zakończone!", "Перенос завершён!", "Перенесення завершено!", "転送が完了しました！", "전송 완료!", "传输完成！"),
    "Welcome to AuraAmp" to r("Velkommen til AuraAmp", "Willkommen bei AuraAmp", "Bienvenue dans AuraAmp", "Bienvenido a AuraAmp", "Bem-vindo ao AuraAmp", "Welkom bij AuraAmp", "Velkommen til AuraAmp", "Välkommen till AuraAmp", "Witamy w AuraAmp", "Добро пожаловать в AuraAmp", "Ласкаво просимо в AuraAmp", "AuraAmp へようこそ", "AuraAmp에 오신 것을 환영합니다", "欢迎使用 AuraAmp"),
    "Choose how you want to set up this device." to r("Velg hvordan du vil sette opp denne enheten.", "Wähle, wie du dieses Gerät einrichten möchtest.", "Choisissez comment configurer cet appareil.", "Elige cómo quieres configurar este dispositivo.", "Escolha como configurar este dispositivo.", "Kies hoe je dit apparaat wilt instellen.", "Vælg hvordan du vil opsætte denne enhed.", "Välj hur du vill konfigurera den här enheten.", "Wybierz, jak chcesz skonfigurować to urządzenie.", "Выберите способ настройки этого устройства.", "Виберіть, як налаштувати цей пристрій.", "このデバイスのセットアップ方法を選択してください。", "이 기기를 설정하는 방법을 선택하세요.", "选择如何设置此设备。"),
    "Restore from AuraCore" to r("Gjenopprett fra AuraCore", "Von AuraCore wiederherstellen", "Restaurer depuis AuraCore", "Restaurar desde AuraCore", "Restaurar do AuraCore", "Herstellen vanaf AuraCore", "Gendan fra AuraCore", "Återställ från AuraCore", "Przywróć z AuraCore", "Восстановить из AuraCore", "Відновити з AuraCore", "AuraCore から復元", "AuraCore에서 복원", "从 AuraCore 恢复"),
    "Transfer from Aura App or Device" to r("Overfør fra Aura-app eller enhet", "Von Aura-App oder Gerät übertragen", "Transférer depuis une app ou un appareil Aura", "Transferir desde app o dispositivo Aura", "Transferir de app ou dispositivo Aura", "Overzetten van Aura-app of apparaat", "Overfør fra Aura-app eller enhed", "Överför från Aura-app eller enhet", "Przenieś z aplikacji lub urządzenia Aura", "Перенести из приложения или устройства Aura", "Перенести з застосунку або пристрою Aura", "Aura アプリまたはデバイスから転送", "Aura 앱 또는 기기에서 전송", "从 Aura 应用或设备传输"),
    "Start Fresh" to r("Start helt på nytt", "Neu beginnen", "Commencer à zéro", "Empezar de cero", "Começar do zero", "Opnieuw beginnen", "Start forfra", "Börja om", "Zacznij od nowa", "Начать с нуля", "Почати спочатку", "新しく始める", "새로 시작", "全新开始"),
    "Sync Now" to r("Synkroniser nå", "Jetzt synchronisieren", "Synchroniser", "Sincronizar ahora", "Sincronizar agora", "Nu synchroniseren", "Synkroniser nu", "Synkronisera nu", "Synchronizuj teraz", "Синхронизировать", "Синхронізувати", "今すぐ同期", "지금 동기화", "立即同步"),
    "Pair Device" to r("Par enhet", "Gerät koppeln", "Jumeler un appareil", "Emparejar dispositivo", "Emparelhar dispositivo", "Apparaat koppelen", "Par enhed", "Para enhet", "Sparuj urządzenie", "Подключить устройство", "Сполучити пристрій", "デバイスをペアリング", "기기 페어링", "配对设备"),
    "Unpair" to r("Koble fra", "Trennen", "Dissocier", "Desvincular", "Desemparelhar", "Ontkoppelen", "Fjern parring", "Koppla från", "Rozłącz", "Отключить", "Відключити", "ペアリング解除", "연결 해제", "取消配对"),
    "Main Profile" to r("Hovedprofil", "Hauptprofil", "Profil principal", "Perfil principal", "Perfil principal", "Hoofdprofiel", "Hovedprofil", "Huvudprofil", "Profil główny", "Основной профиль", "Головний профіль", "メインプロフィール", "기본 프로필", "主配置文件"),
    "No other Aura apps or devices found yet." to r("Ingen andre Aura-apper eller enheter funnet ennå.", "Noch keine anderen Aura-Apps oder Geräte gefunden.", "Aucune autre app ou appareil Aura trouvé.", "Aún no se encontraron otras apps o dispositivos Aura.", "Ainda não foram encontradas outras apps ou dispositivos Aura.", "Nog geen andere Aura-apps of apparaten gevonden.", "Ingen andre Aura-apps eller enheder fundet endnu.", "Inga andra Aura-appar eller enheter hittades ännu.", "Nie znaleziono innych aplikacji ani urządzeń Aura.", "Другие приложения или устройства Aura пока не найдены.", "Інші застосунки або пристрої Aura поки не знайдено.", "他の Aura アプリまたはデバイスはまだ見つかりません。", "아직 다른 Aura 앱이나 기기를 찾을 수 없습니다.", "尚未找到其他 Aura 应用或设备。"),
    "Continue" to r("Fortsett", "Weiter", "Continuer", "Continuar", "Continuar", "Doorgaan", "Fortsæt", "Fortsätt", "Dalej", "Продолжить", "Продовжити", "続ける", "계속", "继续"),
    "Playing on Sonos" to r("Spiller på Sonos", "Wiedergabe auf Sonos", "Lecture sur Sonos", "Reproduciendo en Sonos", "A reproduzir no Sonos", "Afspelen op Sonos", "Afspiller på Sonos", "Spelar på Sonos", "Odtwarzanie na Sonos", "Воспроизведение на Sonos", "Відтворення на Sonos", "Sonos で再生中", "Sonos에서 재생 중", "正在 Sonos 上播放"),
    "Sonos LAN · tap to stream" to r("Sonos LAN · trykk for å strømme", "Sonos LAN · tippen zum Streamen", "Sonos LAN · toucher pour diffuser", "Sonos LAN · toca para transmitir", "Sonos LAN · tocar para transmitir", "Sonos LAN · tik om te streamen", "Sonos LAN · tryk for at streame", "Sonos LAN · tryck för att strömma", "Sonos LAN · dotknij, aby przesłać", "Sonos LAN · нажмите для трансляции", "Sonos LAN · торкніться для трансляції", "Sonos LAN · タップしてストリーミング", "Sonos LAN · 탭하여 스트리밍", "Sonos LAN · 点击进行串流"),
    "Enter the 6-digit code shown on %s" to r("Tast inn den 6-sifrede koden som vises på %s", "Gib den 6-stelligen Code ein, der auf %s angezeigt wird", "Saisissez le code à 6 chiffres affiché sur %s", "Introduce el código de 6 dígitos que aparece en %s", "Introduza o código de 6 dígitos apresentado em %s", "Voer de 6-cijferige code in die op %s wordt weergegeven", "Indtast den 6-cifrede kode, der vises på %s", "Ange den 6-siffriga koden som visas på %s", "Wprowadź 6-cyfrowy kod wyświetlany na %s", "Введите 6-значный код, показанный на %s", "Введіть 6-значний код, показаний на %s", "%s に表示されている 6 桁のコードを入力してください", "%s에 표시된 6자리 코드를 입력하세요", "输入在 %s 上显示的 6 位代码"),
    "AuraConnect is not initialized" to r("AuraConnect er ikke initialisert", "AuraConnect ist nicht initialisiert", "AuraConnect n’est pas initialisé", "AuraConnect no está inicializado", "AuraConnect não está inicializado", "AuraConnect is niet geïnitialiseerd", "AuraConnect er ikke initialiseret", "AuraConnect är inte initierad", "AuraConnect nie jest zainicjowany", "AuraConnect не инициализирован", "AuraConnect не ініціалізовано", "AuraConnect が初期化されていません", "AuraConnect가 초기화되지 않았습니다", "AuraConnect 未初始化"),
    "Notifications for new releases from followed artists, downloads and AuraConnect updates" to r("Varsler om nye utgivelser fra fulgte artister, nedlastinger og AuraConnect-oppdateringer", "Benachrichtigungen über neue Veröffentlichungen von Künstlern, Downloads und AuraConnect-Updates", "Notifications pour les nouveautés des artistes suivis, téléchargements et mises à jour AuraConnect", "Notificaciones de nuevos lanzamientos de artistas seguidos, descargas y actualizaciones de AuraConnect", "Notificações de novos lançamentos de artistas seguidos, transferências e atualizações do AuraConnect", "Meldingen voor nieuwe releases van gevolgde artiesten, downloads en AuraConnect-updates", "Notifikationer om nye udgivelser fra fulgte kunstnere, downloads og AuraConnect-opdateringer", "Aviseringar om nya släpp från följda artister, nedladdningar och AuraConnect-uppdateringar", "Powiadomienia o nowych wydaniach obserwowanych wykonawców, pobraniach i aktualizacjach AuraConnect", "Уведомления о новых релизах отслеживаемых исполнителей, загрузках и обновлениях AuraConnect", "Сповіщення про нові релізи відстежуваних виконавців, завантаження та оновлення AuraConnect", "フォロー中のアーティストの新譜、ダウンロード、AuraConnect の更新に関する通知", "팔로우한 아티스트의 새 릴리스, 다운로드 및 AuraConnect 업데이트 알림", "关注艺术家的最新发行、下载和 AuraConnect 更新通知"),
    "Connection" to r("Tilkobling", "Verbindung", "Connexion", "Conexión", "Ligação", "Verbinding", "Forbindelse", "Anslutning", "Połączenie", "Подключение", "Підключення", "接続", "연결", "连接"),
    "Local URL" to r("Lokal URL", "Lokale URL", "URL locale", "URL local", "URL local", "Lokale URL", "Lokal URL", "Lokal URL", "Lokalny URL", "Локальный URL", "Локальний URL", "ローカルURL", "로컬 URL", "本地 URL"),
    "Secure URL" to r("Sikker URL", "Sichere URL", "URL sécurisée", "URL segura", "URL segura", "Veilige URL", "Sikker URL", "Säker URL", "Bezpieczny URL", "Безопасный URL", "Безпечний URL", "セキュアURL", "보안 URL", "安全 URL"),
    "Protected with AuraGuard." to r("Beskyttet med AuraGuard.", "Geschützt mit AuraGuard.", "Protégé par AuraGuard.", "Protegido con AuraGuard.", "Protegido com AuraGuard.", "Beveiligd met AuraGuard.", "Beskyttet med AuraGuard.", "Skyddad med AuraGuard.", "Chronione przez AuraGuard.", "Защищено с помощью AuraGuard.", "Захищено за допомогою AuraGuard.", "AuraGuard で保護されています。", "AuraGuard로 보호됨.", "受 AuraGuard 保护。"),
    "AuraGuard is waiting for activation." to r("AuraGuard venter på aktivering.", "AuraGuard wartet auf Aktivierung.", "AuraGuard est en attente d'activation.", "AuraGuard está esperando activación.", "AuraGuard está a aguardar ativação.", "AuraGuard wacht op activering.", "AuraGuard venter på aktivering.", "AuraGuard väntar på aktivering.", "AuraGuard czeka na aktywację.", "AuraGuard ожидает активации.", "AuraGuard очікує активації.", "AuraGuard はアクティベーション待機中です。", "AuraGuard 활성화 대기 중.", "AuraGuard 等待激活。"),
    "AuraGuard is not available on this device." to r("AuraGuard er ikke tilgjengelig på denne enheten.", "AuraGuard ist auf diesem Gerät nicht verfügbar.", "AuraGuard n'est pas disponible sur cet appareil.", "AuraGuard no está disponible en este dispositivo.", "AuraGuard não está disponível neste dispositivo.", "AuraGuard is niet beschikbaar op dit apparaat.", "AuraGuard er ikke tilgængelig på denne enhed.", "AuraGuard är inte tillgängligt på den här enheten.", "AuraGuard nie jest dostępny na tym urządzeniu.", "AuraGuard недоступен на этом устройстве.", "AuraGuard недоступний на цьому пристрої.", "このデバイスでは AuraGuard を利用できません。", "이 기기에서는 AuraGuard를 사용할 수 없습니다.", "此设备不支持 AuraGuard。"),
)

/** [english] in the app's language, with [args] put in its placeholders. */
fun tr(english: String, vararg args: Any?): String {
    val text = I18n.text(english)
    if (args.isEmpty()) return text
    return runCatching { String.format(Locale.getDefault(), text, *args) }
        .getOrElse { String.format(Locale.ROOT, english, *args) }
}

/** One table row: the translations in [I18n.LANGUAGES] order (the unit test checks that every row has all 14). */
internal fun r(vararg texts: String): Array<String> = arrayOf(*texts)

/** A two-colour heading ("Your" + "Library"): the translated phrase split after its first word. Languages without
 *  spaces get it all in the accent colour. */
fun twoTone(english: String): Pair<String, String> {
    val text = I18n.text(english)
    val space = text.indexOf(' ')
    return if (space < 0) "" to text else text.substring(0, space + 1) to text.substring(space + 1)
}
