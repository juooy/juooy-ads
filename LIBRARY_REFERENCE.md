# juooy-ads — Library Reference

KMP (Android + iOS) AdMob 래퍼. `commonMain`에서 공통 인터페이스로 광고를 제어하고, 플랫폼별 구현체가 실제 SDK를 호출한다.

---

## 설치 (Android, GitHub Packages)

버전 태그(`vX.Y.Z.W`)를 올리면 GitHub Actions가 그 버전을 GitHub Packages에 발행한다. 앱은 정확한 버전을 적어 받는다. 공개 저장소여도 GitHub Packages의 Maven 저장소는 내려받을 때 토큰이 필요하다(classic 토큰만 지원).

1. 토큰: GitHub에서 classic 토큰을 `read:packages` 권한만으로 만들고, 저장소가 아닌 `~/.gradle/gradle.properties`에 넣는다.

```properties
gpr.user=<GitHub 사용자 이름>
gpr.key=<read:packages 토큰>
```

2. `settings.gradle.kts`의 `dependencyResolutionManagement.repositories`에 추가하고, 기존 `includeBuild("../juooy-ads")` 블록은 지운다. Pangle 저장소는 그대로 둔다.

```kotlin
maven {
    url = uri("https://maven.pkg.github.com/juooy/juooy-ads")
    credentials {
        username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GPR_USER")
        password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GPR_KEY")
    }
    content { includeGroup("com.juooy") }
}
```

3. 의존성: `kr.co.juooy:ads`(includeBuild 치환용 좌표)를 버전이 있는 좌표로 바꾼다.

```kotlin
implementation("com.juooy:ads-android:1.3.0.0")
```

4. 앱 CI: `GPR_USER` / `GPR_KEY`를 저장소 시크릿에서 환경 변수로 넘긴다. juooy-ads를 형제 폴더로 checkout 하던 단계는 지운다.

juooy-ads 자체를 고치며 앱에서 바로 확인할 때만 로컬에서 `includeBuild`를 잠시 켠다. 커밋에는 넣지 않는다.

---

## 핵심 타입

```kotlin
// 공통
expect class PlatformContext       // Android = Activity, iOS = UIViewController
expect class PlatformNativeAd {    // Android wraps NativeAd, iOS wraps GADNativeAd
    fun destroy()
}

data class AdConfig(
    val appId: String,
    val bannerAdUnitId: String,
    val interstitialAdUnitId: String,
    val rewardedAdUnitId: String,
    val nativeAdUnitId: String,
    val exitAdUnitId: String,
    val openAdUnitId: String = "",
    val isTestMode: Boolean = false
)

data class AdError(val code: Int, val message: String, val type: AdType)
enum class AdType { BANNER, INTERSTITIAL, REWARDED, NATIVE, APP_OPEN }

interface AdEventListener {
    fun onAdLoaded(type: AdType) {}
    fun onAdFailed(error: AdError) {}
    fun onUserEarnedReward(amount: Int, rewardType: String) {}
    fun onAdRevenuePaid(value: Double, currencyCode: String) {}
    // 전면(전면/보상형) 광고 — 화면 덮기 직전, 클릭, 로드됐지만 노출 실패
    fun onAdShown(type: AdType) {}
    fun onAdClicked(type: AdType) {}
    fun onAdFailedToShow(error: AdError) {}  // onAdFailed 도 함께 호출됨
}
```

---

## AdManager 인터페이스 (commonMain)

```kotlin
interface AdManager {
    val config: AdConfig?
    fun isInitialized(): Boolean

    // 1단계: 항상 먼저 호출
    fun initialize(config: AdConfig, listener: AdEventListener? = null)

    // 2단계: 플랫폼 컨텍스트로 SDK 초기화 (동의 요청 포함)
    fun initializeWithPlatformContext(context: PlatformContext, onReady: (() -> Unit)? = null)

    fun showInterstitial(context: PlatformContext, onDismissed: (() -> Unit)? = null): Boolean
    fun showRewarded(
        context: PlatformContext,
        onUserEarnedReward: (amount: Int, type: String) -> Unit,
        onDismissed: (() -> Unit)? = null
    ): Boolean

    fun loadNativeAd(
        context: PlatformContext,
        adUnitId: String,
        onLoaded: (PlatformNativeAd) -> Unit,
        onFailed: ((AdError) -> Unit)? = null
    )
}

// 전역 접근
object AdManagerProvider {
    fun set(manager: AdManager)
    fun get(): AdManager           // 미설정 시 throw
    fun getOrNull(): AdManager?
}
```

---

## Android 설정

### Application.onCreate()

```kotlin
val adManager = AndroidAdManager()
adManager.initialize(
    AdConfig(
        appId = "ca-app-pub-xxx~yyy",
        bannerAdUnitId = "ca-app-pub-xxx/yyy",
        interstitialAdUnitId = "ca-app-pub-xxx/yyy",
        rewardedAdUnitId = "ca-app-pub-xxx/yyy",
        nativeAdUnitId = "ca-app-pub-xxx/yyy",
        exitAdUnitId = "ca-app-pub-xxx/yyy",
        openAdUnitId = "ca-app-pub-xxx/yyy",  // App Open 사용 시
        isTestMode = BuildConfig.DEBUG
    )
)
AdManagerProvider.set(adManager)
```

### Activity에서 SDK 초기화 (동의 포함)

```kotlin
// ConsentStrategy 기본값 = UmpConsentStrategy (GDPR UMP)
// 동의 정보 갱신 자체가 실패(AdMob 개인정보 메시지 미설정·오프라인)해 상태가 UNKNOWN이면 SDK 초기화를 진행한다.
// 상태가 확정됐는데 광고 불가(동의 필요·미동의)면 초기화하지 않는다. 출시 전 AdMob 콘솔에 GDPR 메시지를 만들 것.
adManager.initializeWithActivity(
    activity = this,
    consentStrategy = UmpConsentStrategy(),  // 테스트: NoOpConsentStrategy()
    onReady = { /* 광고 노출 가능 */ }
)
// 또는 공통 인터페이스로:
adManager.initializeWithPlatformContext(context = this, onReady = { })
```

혼합 연령 대상 앱은 `initializeWithActivity`에 `UmpConsentStrategy(underAgeOfConsent = true)`를 전달해 동의 연령 미만 사용자에게 UMP 동의 양식을 표시하지 않도록 한다. 기본값은 `false`다. 광고 요청의 연령 설정은 광고 SDK에 별도로 적용한다.

### 배너 (Compose)

```kotlin
BannerAdView(
    adUnitId = "ca-app-pub-xxx/yyy",
    adSize = AdSize.BANNER,           // 기본값
    modifier = Modifier.fillMaxWidth(),
    onAdLoaded = { },
    onAdFailed = { error -> }
)
```

### 전면 / 보상형

```kotlin
// 전면 — preloadInterstitial()은 initializeWithActivity 내부에서 자동 호출
adManager.showInterstitial(activity) { /* onDismissed */ }

// 보상형
adManager.showRewarded(
    context = activity,
    onUserEarnedReward = { amount, type -> },
    onDismissed = { }
)
```

### App Open (Android)

```kotlin
// AppOpenAdManager는 AndroidAdManager에만 있음
val appOpenManager = AppOpenAdManager(adManager)
appOpenManager.currentActivity = this

// 광고 노출 후 콜백 (선택)
appOpenManager.onAdShown = { /* 광고가 화면에 표시된 직후 실행 */ }

// ProcessLifecycleOwner에 등록 → 포그라운드 진입 시 자동 노출
ProcessLifecycleOwner.get().lifecycle.addObserver(appOpenManager)

// 특정 화면에서 억제 (예: 결제 화면)
appOpenManager.isAdSuppressed = true
```

### 네이티브 광고

```kotlin
adManager.loadNativeAd(
    context = activity,
    adUnitId = "ca-app-pub-xxx/yyy",
    onLoaded = { platformNativeAd ->
        // 기본 카드 레이아웃(juooy_ads_native_medium)으로 렌더링
        val adView = NativeAdViewBinder.inflate(container)
        container.addView(adView)
        NativeAdViewBinder.bind(adView, platformNativeAd)
        // 직접 그리려면 platformNativeAd.nativeAd (com.google.android.gms.ads.nativead.NativeAd) 사용
    },
    onFailed = { error -> }
)
// 화면 종료 시 platformNativeAd.destroy()
```

- 레이아웃은 XML `<include layout="@layout/juooy_ads_native_medium" />`로 넣고 `bind(findViewById(R.id.juooy_ads_native_ad_view), ad)`도 가능
- 리소스는 `juooy_ads_` 접두어. 배지 문구는 `juooy_ads_badge`(en "Ad" / ko "광고") — 앱에서 같은 이름으로 덮어쓰기 가능
- `onReady`는 init 진행 중 여러 번 호출돼도 큐에 쌓였다가 한 번씩 실행된다 (Base Activity + 하위 Activity 동시 호출 안전)

---

## iOS 설정

### AppDelegate (또는 SwiftUI @main)

```swift
// Kotlin에서 초기화
let adManager = IosAdManager()
adManager.initialize(
    config: AdConfig(
        appId: "ca-app-pub-xxx~yyy",
        bannerAdUnitId: "ca-app-pub-xxx/yyy",
        interstitialAdUnitId: "ca-app-pub-xxx/yyy",
        rewardedAdUnitId: "ca-app-pub-xxx/yyy",
        nativeAdUnitId: "ca-app-pub-xxx/yyy",
        exitAdUnitId: "ca-app-pub-xxx/yyy",
        openAdUnitId: "ca-app-pub-xxx/yyy",
        isTestMode: true
    ),
    listener: nil
)
AdManagerProvider.shared.set(manager: adManager)
```

### SDK 초기화 (ATT 동의 포함)

```swift
// consentStrategy 기본값 = AttIosConsentStrategy (ATT 팝업)
adManager.initializeWithViewController(
    viewController: self,
    consentStrategy: AttIosConsentStrategy(),  // 테스트: NoOpIosConsentStrategy()
    onReady: { /* 광고 노출 가능 */ }
)
// 또는 공통 인터페이스로:
adManager.initializeWithPlatformContext(context: self, onReady: { })
```

### 배너 (UIKit)

```swift
let bannerManager = IosBannerAdManager(adManager: adManager)
let bannerView = bannerManager.loadBannerAd(
    viewController: self,
    adUnitId: "ca-app-pub-xxx/yyy",
    onLoaded: { },
    onFailed: { error in }
)
view.addSubview(bannerView)
// SwiftUI: UIViewRepresentable로 wrapping
```

### 전면 / 보상형

```swift
// 전면 — preloadInterstitial()은 initializeWithViewController 내부에서 자동 호출
adManager.showInterstitial(context: self, onDismissed: nil)

// 보상형
adManager.showRewarded(
    context: self,
    onUserEarnedReward: { amount, type in },
    onDismissed: nil
)
```

### App Open (iOS)

```swift
// Android의 자동 생명주기 훅 없음 — 수동으로 호출해야 함
let appOpenManager = IosAppOpenAdManager(adManager: adManager)

// SceneDelegate 또는 AppDelegate에서:
func sceneDidBecomeActive(_ scene: UIScene) {
    appOpenManager.showIfAvailable(viewController: rootVC, onDismissed: nil)
}

// 억제
appOpenManager.isAdSuppressed = true
```

### 네이티브 광고

```swift
adManager.loadNativeAd(
    context: self,
    adUnitId: "ca-app-pub-xxx/yyy",
    onLoaded: { platformNativeAd in
        // 기본 카드 뷰 (Dynamic Type 폰트)
        let adView = IosNativeAdViewFactory.shared.createNativeAdView(
            ad: platformNativeAd,
            badgeText: NSLocalizedString("ad_badge", comment: "")
        )
        stackView.addArrangedSubview(adView)
        // 직접 그리려면 platformNativeAd.gadNativeAd (GADNativeAd) 사용
    },
    onFailed: { error in }
)
```

---

## 공통 코드에서 사용 (commonMain)

```kotlin
// 초기화 이후 어디서든
val manager = AdManagerProvider.get()

manager.showInterstitial(context) { /* onDismissed */ }

manager.loadNativeAd(
    context = context,
    adUnitId = manager.config?.nativeAdUnitId ?: "",
    onLoaded = { ad ->
        // PlatformNativeAd.destroy()는 공통 코드에서 호출 가능
        // 실제 뷰 렌더링은 platformMain에서 처리 (ad.nativeAd / ad.gadNativeAd)
        ad.destroy()
    }
)
```

---

## ConsentStrategy 교체

| 플랫폼 | 프로덕션 | 테스트 |
|--------|---------|--------|
| Android | `UmpConsentStrategy()` | `NoOpConsentStrategy()` |
| iOS | `AttIosConsentStrategy()` | `NoOpIosConsentStrategy()` |

커스텀 전략은 각 인터페이스를 구현:
- Android: `ConsentStrategy.requestConsent(activity, onSuccess, onFailure)`
- iOS: `IosConsentStrategy.requestConsent(onComplete)`

---

## 주의 사항

- `initialize(config)` → `initializeWithPlatformContext(context)` 순서 필수
- Android `showInterstitial`/`showRewarded`: `activity.isFinishing || activity.isDestroyed` 내부에서 자동 체크
- iOS App Open: `applicationDidBecomeActive` 등 생명주기 훅에서 직접 `showIfAvailable()` 호출
- `AdManager` 신규 메서드에는 모두 default 구현 있음 — 소비안 breaking change 없음
- `AdType.NATIVE`, `AdType.APP_OPEN` 추가 시 `when` exhaustive 체크 주의
