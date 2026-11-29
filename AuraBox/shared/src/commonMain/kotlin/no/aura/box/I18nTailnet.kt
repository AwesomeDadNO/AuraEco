package no.aura.box

// Translations for the built-in Tailscale (Settings → AuraCore): English → [nb, de, fr, es, pt, nl, da, sv, pl, ru, uk, ja, ko, zh].
internal val I18nTailnet: Map<String, Array<String>> = mapOf(
    "Built-in Tailscale" to r("Innebygd Tailscale", "Integriertes Tailscale", "Tailscale intégré", "Tailscale integrado", "Tailscale integrado", "Ingebouwde Tailscale", "Indbygget Tailscale", "Inbyggd Tailscale", "Wbudowany Tailscale", "Встроенный Tailscale", "Вбудований Tailscale", "内蔵 Tailscale", "내장 Tailscale", "内置 Tailscale"),
    "Connecting to Tailscale …" to r("Kobler til Tailscale …", "Verbindung mit Tailscale …", "Connexion à Tailscale …", "Conectando con Tailscale …", "A ligar ao Tailscale …", "Verbinden met Tailscale …", "Forbinder til Tailscale …", "Ansluter till Tailscale …", "Łączenie z Tailscale …", "Подключение к Tailscale …", "Підключення до Tailscale …", "Tailscale に接続中 …", "Tailscale에 연결 중 …", "正在连接 Tailscale …"),
    "Tailscale could not connect." to r("Tailscale fikk ikke koblet til.", "Tailscale konnte keine Verbindung herstellen.", "Tailscale n'a pas pu se connecter.", "Tailscale no pudo conectarse.", "O Tailscale não conseguiu ligar.", "Tailscale kon geen verbinding maken.", "Tailscale kunne ikke forbinde.", "Tailscale kunde inte ansluta.", "Tailscale nie mógł się połączyć.", "Tailscale не удалось подключиться.", "Tailscale не вдалося підключитися.", "Tailscale に接続できませんでした。", "Tailscale에 연결하지 못했습니다.", "Tailscale 无法连接。"),
    "Connected. AuraCore is reachable from anywhere through %s." to r(
        "Tilkoblet. AuraCore kan nås fra hvor som helst via %s.", "Verbunden. AuraCore ist über %s von überall erreichbar.",
        "Connecté. AuraCore est joignable partout via %s.", "Conectado. AuraCore es accesible desde cualquier lugar a través de %s.",
        "Ligado. O AuraCore está acessível em qualquer lugar através de %s.", "Verbonden. AuraCore is overal bereikbaar via %s.",
        "Forbundet. AuraCore kan nås overalt via %s.", "Ansluten. AuraCore nås varifrån som helst via %s.",
        "Połączono. AuraCore jest dostępny z każdego miejsca przez %s.", "Подключено. AuraCore доступен откуда угодно через %s.",
        "Підключено. AuraCore доступний звідусіль через %s.", "接続済み。%s 経由でどこからでも AuraCore に接続できます。",
        "연결됨. %s를 통해 어디서나 AuraCore에 접속할 수 있습니다.", "已连接。可通过 %s 在任何地方访问 AuraCore。"),
    "Not connected." to r("Ikke tilkoblet.", "Nicht verbunden.", "Non connecté.", "No conectado.", "Não ligado.", "Niet verbonden.", "Ikke forbundet.", "Inte ansluten.", "Brak połączenia.", "Не подключено.", "Не підключено.", "未接続。", "연결되지 않음.", "未连接。"),
    "Reach AuraCore away from home without the Tailscale app." to r(
        "Nå AuraCore borte fra hjemmet uten Tailscale-appen.", "Erreiche AuraCore unterwegs ohne die Tailscale-App.",
        "Accédez à AuraCore hors de chez vous sans l'app Tailscale.", "Accede a AuraCore fuera de casa sin la app de Tailscale.",
        "Aceda ao AuraCore fora de casa sem a app Tailscale.", "Bereik AuraCore buitenshuis zonder de Tailscale-app.",
        "Nå AuraCore væk hjemmefra uden Tailscale-appen.", "Nå AuraCore borta från hemmet utan Tailscale-appen.",
        "Łącz się z AuraCore poza domem bez aplikacji Tailscale.", "Подключайтесь к AuraCore вне дома без приложения Tailscale.",
        "Підключайтеся до AuraCore поза домом без застосунку Tailscale.", "Tailscale アプリなしで外出先から AuraCore に接続できます。",
        "Tailscale 앱 없이 집 밖에서도 AuraCore에 접속하세요.", "无需 Tailscale 应用即可在外访问 AuraCore。"),
    "Pair with AuraCore first." to r("Par med AuraCore først.", "Kopple zuerst AuraCore.", "Associez d'abord AuraCore.", "Empareja primero AuraCore.", "Emparelhe primeiro o AuraCore.", "Koppel eerst AuraCore.", "Par med AuraCore først.", "Para med AuraCore först.", "Najpierw sparuj AuraCore.", "Сначала выполните сопряжение с AuraCore.", "Спершу спарте AuraCore.", "先に AuraCore とペアリングしてください。", "먼저 AuraCore와 페어링하세요.", "请先与 AuraCore 配对。"),
    "Connect through AuraCore" to r("Koble til via AuraCore", "Über AuraCore verbinden", "Se connecter via AuraCore", "Conectar a través de AuraCore", "Ligar através do AuraCore", "Verbinden via AuraCore", "Forbind via AuraCore", "Anslut via AuraCore", "Połącz przez AuraCore", "Подключиться через AuraCore", "Підключитися через AuraCore", "AuraCore 経由で接続", "AuraCore를 통해 연결", "通过 AuraCore 连接"),
    "Turn off" to r("Slå av", "Ausschalten", "Désactiver", "Desactivar", "Desligar", "Uitschakelen", "Slå fra", "Stäng av", "Wyłącz", "Выключить", "Вимкнути", "オフにする", "끄기", "关闭"),
    "AuraCore did not send a Tailscale key." to r("AuraCore sendte ingen Tailscale-nøkkel.", "AuraCore hat keinen Tailscale-Schlüssel gesendet.", "AuraCore n'a pas envoyé de clé Tailscale.", "AuraCore no envió una clave de Tailscale.", "O AuraCore não enviou uma chave Tailscale.", "AuraCore heeft geen Tailscale-sleutel gestuurd.", "AuraCore sendte ingen Tailscale-nøgle.", "AuraCore skickade ingen Tailscale-nyckel.", "AuraCore nie wysłał klucza Tailscale.", "AuraCore не прислал ключ Tailscale.", "AuraCore не надіслав ключ Tailscale.", "AuraCore から Tailscale キーが届きませんでした。", "AuraCore가 Tailscale 키를 보내지 않았습니다.", "AuraCore 未发送 Tailscale 密钥。"),
)
