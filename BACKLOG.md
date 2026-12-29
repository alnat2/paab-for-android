# Backlog

## UI / Player

### [OPEN] Убрать дублирование названия и подзаголовка у единичной аудиокниги в `PlayerView`
- **Контекст:** В `AudiobookStorageScanner.kt` для однофайловой аудиокниги (`isSingleFile = true`) `AudiobookEntity.title` и `AudiobookTrackEntity.title` формируются одинаково (имя файла без расширения). В результате в `HomeViewModel.kt` / `HomeScreen.kt` (`HomePlayerCard`) у играющей единичной аудиокниги в `PlayerView` заголовок и подзаголовок (`podcastTitle`) показывают одну и ту же строку (например, `Standalone Story` / `Standalone Story`).
- **Что сделать:**
  - Определить целевое поведение для подзаголовка `PlayerView` при `isSingleFile = true` (например, показывать `audiobook.author`, если он задан и не `"Unknown Author"`, либо скрывать строку подзаголовка при совпадении с `title`).
  - Обновить `HomeViewModel.kt` / `HomeScreen.kt` / `PlayerView.kt` и покрыть кейс тестами в `HomeViewModelTest.kt` и `HomeScreenTest.kt`.

## Tech Debt / Network & Repository

*(Неблокирующие minor follow-up'ы по итогам аудита и ревью `7b549707..5cdc5a33`, релиз `2.0.12 (14)`.)*

### [OPEN] Process-wide scoped SOCKS5 credentials при одновременной проверке активного endpoint
- **Контекст:** В `ProxyHttpClientFactory.kt` (`withScopedSocksProxyCredentials`) и `ProxyHealthService.kt` (`checkProxy`) временные креды проверяемого сервера регистрируются на уровне процесса по ключу `(normalizedHost, port)`. Параллельные пробы к одному и тому же ключу сериализуются через ref-counted `Mutex`, но обычный трафик приложения не блокируется. Причина ограничения: OkHttp 4.12 для `Proxy.Type.SOCKS` вызывает `new Socket(proxy)` напрямую, минуя `SocketFactory`.
- **Риск:** Только если одновременно с живым SOCKS5-запросом на активный прокси пользователь запускает проверку сервера на **том же** `host:port` (или алиасе вроде `localhost` / `127.0.0.1`) с другими кредами или без пароля — на время проверки обычный запрос может подхватить креды пробы либо быть замаскирован blank-auth пробой.
- **Когда вернуться:** Если потребуется полная изоляция проверок (потребуется свой SOCKS5 handshake/обёртка вместо `java.net.SocksSocketImpl`).

### [OPEN] Убрать тестовый хук `opmlInterFeedDelayMs` из `PodcastRepository`
- **Контекст:** В `PodcastRepository.kt` добавлено поле `@Volatile internal var opmlInterFeedDelayMs: Long = 120L`, используемое в `importOpml` только ради детерминированного окна отмены в `PodcastRepositoryCancellationTest.kt` (выставляется `2_000L`).
- **Что сделать:** При очередном рефакторинге `PodcastRepository` / `importOpml` перенести задержку в параметр метода/конструктора, чтобы не держать изменяемое тестовое состояние в `@Singleton`-репозитории.

### [OPEN] Чтение тела и парсинг RSS на общем async `Dispatcher` OkHttp
- **Контекст:** В `PodcastRepository.kt` (`fetchAndParseFeed` / `executeCancellable`) `RssFeedParser.parse(body.buffered())` выполняется внутри `Callback.onResponse` на общем пуле потоков `ProxyHttpClientFactory.dynamicClient`. Это сделано ради немедленного закрытия сокета при отмене корутины без `@ExperimentalCoroutinesApi`. `Semaphore(4)` ограничивает только `refreshAllPodcasts`, но не произвольные параллельные вызовы `addPodcastByFeedUrl` / `refreshPodcast`.
- **Риск:** При большом количестве одновременных медленных/тяжёлых RSS-лент потоки общего dispatcher могут временно задерживать другие запросы (`SmartListeningManager`, resolver, `IpGeoService`).
- **Когда вернуться:** Если появятся заметные задержки сети при массовом добавлении/обновлении; минимальный шаг — общий `Semaphore` на `fetchAndParseFeed`, более полный — вынос чтения/парсинга на `Dispatchers.IO` с гарантированным закрытием `Response` при отмене.
