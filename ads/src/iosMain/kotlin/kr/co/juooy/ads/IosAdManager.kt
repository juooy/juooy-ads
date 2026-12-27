@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package kr.co.juooy.ads

import cocoapods.Google_Mobile_Ads_SDK.GADAdLoader
import cocoapods.Google_Mobile_Ads_SDK.GADFullScreenContentDelegateProtocol
import cocoapods.Google_Mobile_Ads_SDK.GADFullScreenPresentingAdProtocol
import cocoapods.Google_Mobile_Ads_SDK.GADInterstitialAd
import cocoapods.Google_Mobile_Ads_SDK.GADMobileAds
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAd
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAdLoaderDelegateProtocol
import cocoapods.Google_Mobile_Ads_SDK.GADRequest
import cocoapods.Google_Mobile_Ads_SDK.GADRewardedAd
import cocoapods.Google_Mobile_Ads_SDK.GADAdLoaderAdTypeNative
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.NSError
import platform.UIKit.UIViewController
import platform.darwin.NSObject

private const val TAG = "IosAdManager"

private fun currentTimeMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

class IosAdManager : AdManager {

    override var config: AdConfig? = null
        private set

    private var listener: AdEventListener? = null

    private var initCalled = false
    private var _isInitialized = false
    private val readyGate = ReadyGate()

    private val interstitialSlot = ExpiringAdSlot<GADInterstitialAd> { currentTimeMs() }
    private var isLoadingInterstitial = false
    private var interstitialAdsEnabled = true
    private var interstitialLoadGeneration = 0L
    private val rewardedSlot = ExpiringAdSlot<GADRewardedAd> { currentTimeMs() }
    private var isLoadingRewarded = false
    private var isShowingFullScreen = false

    private var activeInterstitialDelegate: InterstitialDelegate? = null
    private var activeRewardedDelegate: RewardedDelegate? = null
    private val activeNativeLoaders = mutableMapOf<GADAdLoader, NativeAdLoaderDelegate>()

    override fun initialize(config: AdConfig, listener: AdEventListener?) {
        this.config = config
        this.listener = listener
    }

    fun initializeWithViewController(
        viewController: UIViewController,
        consentStrategy: IosConsentStrategy = AttIosConsentStrategy(),
        onReady: (() -> Unit)? = null
    ) {
        val cfg = config ?: run {
            println("[$TAG] initialize(AdConfig) must be called before initializeWithViewController()")
            return
        }
        // Queue before the initCalled check: a second caller during in-flight init must not lose onReady
        readyGate.await(onReady)
        if (initCalled) return
        initCalled = true
        consentStrategy.requestConsent { startGAD(cfg) }
    }

    private fun startGAD(cfg: AdConfig) {

        if (cfg.isTestMode) {
            GADMobileAds.sharedInstance().requestConfiguration.testDeviceIdentifiers =
                listOf("GADSimulatorID")
        }

        var readyFired = false
        val timer = platform.Foundation.NSTimer.scheduledTimerWithTimeInterval(
            interval = 5.0,
            repeats = false
        ) { _ ->
            if (!readyFired) {
                readyFired = true
                println("[$TAG] GADMobileAds.start timed out after 5s")
                listener?.onAdFailed(AdError(-2, "GADMobileAds start timed out", AdType.BANNER))
                readyGate.open()
            }
        }

        GADMobileAds.sharedInstance().startWithCompletionHandler { _ ->
            timer.invalidate()
            if (!readyFired) {
                readyFired = true
                _isInitialized = true
                println("[$TAG] GADMobileAds initialized")
                listener?.onAdLoaded(AdType.BANNER)
                readyGate.open()
                preloadInterstitial()
                preloadRewarded()
            }
        }
    }

    // --- Native ads ---

    override fun loadNativeAd(
        context: PlatformContext,
        adUnitId: String,
        onLoaded: (PlatformNativeAd) -> Unit,
        onFailed: ((AdError) -> Unit)?
    ) {
        if (adUnitId.isBlank()) {
            println("[$TAG] nativeAdUnitId is blank")
            return
        }
        val delegate = NativeAdLoaderDelegate(
            onLoaded = { ad -> onLoaded(PlatformNativeAd(ad)) },
            onFailed = { error ->
                val adError = AdError(error.code.toInt(), error.localizedDescription, AdType.NATIVE)
                listener?.onAdFailed(adError)
                onFailed?.invoke(adError)
            },
            onLoadFinished = { loader -> activeNativeLoaders.remove(loader) }
        )
        val loader = GADAdLoader(
            adUnitID = adUnitId,
            rootViewController = context,
            adTypes = listOf(GADAdLoaderAdTypeNative),
            options = null
        )
        loader.delegate = delegate
        activeNativeLoaders[loader] = delegate
        loader.loadRequest(GADRequest())
    }

    // --- Interstitial ads ---

    /** Call on the main thread. Disabling discards the cached ad and invalidates pending loads. */
    fun setInterstitialAdsEnabled(enabled: Boolean) {
        if (interstitialAdsEnabled == enabled) return
        interstitialAdsEnabled = enabled
        if (!enabled) {
            interstitialLoadGeneration++
            interstitialSlot.clear()
            isLoadingInterstitial = false
        } else if (_isInitialized) {
            preloadInterstitial()
        }
    }

    fun preloadInterstitial() {
        if (!interstitialAdsEnabled) return
        val adUnitId = config?.interstitialAdUnitId?.takeIf { it.isNotBlank() } ?: return
        if (interstitialSlot.fresh() != null || isLoadingInterstitial) return
        isLoadingInterstitial = true
        val generation = interstitialLoadGeneration
        GADInterstitialAd.loadWithAdUnitID(
            adUnitID = adUnitId,
            request = GADRequest()
        ) { ad, error ->
            if (generation != interstitialLoadGeneration) return@loadWithAdUnitID
            isLoadingInterstitial = false
            if (ad != null) {
                interstitialSlot.put(ad)
                listener?.onAdLoaded(AdType.INTERSTITIAL)
            } else {
                val err = error ?: return@loadWithAdUnitID
                println("[$TAG] Interstitial failed: ${err.localizedDescription}")
                listener?.onAdFailed(AdError(err.code.toInt(), err.localizedDescription, AdType.INTERSTITIAL))
            }
        }
    }

    fun hasInterstitial(): Boolean = freshInterstitial() != null

    private fun freshInterstitial(): GADInterstitialAd? =
        interstitialSlot.fresh { preloadInterstitial() }

    // PlatformContext = UIViewController on iOS, so this satisfies both direct API and interface override.
    override fun showInterstitial(context: PlatformContext, onDismissed: (() -> Unit)?): Boolean {
        if (!interstitialAdsEnabled || isShowingFullScreen) return false
        val ad = freshInterstitial() ?: run {
            // A failed preload (e.g. offline at launch) is otherwise never retried in-process
            if (_isInitialized) preloadInterstitial()
            return false
        }
        isShowingFullScreen = true
        val generation = interstitialLoadGeneration
        val delegate = InterstitialDelegate(
            onShown = { listener?.onAdShown(AdType.INTERSTITIAL) },
            onClicked = { listener?.onAdClicked(AdType.INTERSTITIAL) },
            onDismissed = {
                isShowingFullScreen = false
                activeInterstitialDelegate = null
                if (generation == interstitialLoadGeneration) interstitialSlot.clear()
                preloadInterstitial()
                onDismissed?.invoke()
            },
            onFailed = { error ->
                isShowingFullScreen = false
                activeInterstitialDelegate = null
                if (generation == interstitialLoadGeneration) interstitialSlot.clear()
                preloadInterstitial()
                listener?.onAdFailedToShow(error)
                listener?.onAdFailed(error)
                onDismissed?.invoke()
            }
        )
        activeInterstitialDelegate = delegate
        ad.fullScreenContentDelegate = delegate
        ad.presentFromRootViewController(context)
        return true
    }

    // --- Rewarded ads ---

    fun preloadRewarded() {
        val adUnitId = config?.rewardedAdUnitId?.takeIf { it.isNotBlank() } ?: return
        if (rewardedSlot.fresh() != null || isLoadingRewarded) return
        isLoadingRewarded = true
        GADRewardedAd.loadWithAdUnitID(
            adUnitID = adUnitId,
            request = GADRequest()
        ) { ad, error ->
            isLoadingRewarded = false
            if (ad != null) {
                rewardedSlot.put(ad)
                listener?.onAdLoaded(AdType.REWARDED)
            } else {
                val err = error ?: return@loadWithAdUnitID
                println("[$TAG] Rewarded failed: ${err.localizedDescription}")
                listener?.onAdFailed(AdError(err.code.toInt(), err.localizedDescription, AdType.REWARDED))
            }
        }
    }

    fun hasRewarded(): Boolean = freshRewarded() != null

    private fun freshRewarded(): GADRewardedAd? =
        rewardedSlot.fresh { preloadRewarded() }

    // PlatformContext = UIViewController on iOS, so this satisfies both direct API and interface override.
    override fun showRewarded(
        context: PlatformContext,
        onUserEarnedReward: (amount: Int, type: String) -> Unit,
        onDismissed: (() -> Unit)?
    ): Boolean {
        if (isShowingFullScreen) return false
        val ad = freshRewarded() ?: run {
            if (_isInitialized) preloadRewarded()
            return false
        }
        isShowingFullScreen = true
        val delegate = RewardedDelegate(
            onShown = { listener?.onAdShown(AdType.REWARDED) },
            onClicked = { listener?.onAdClicked(AdType.REWARDED) },
            onDismissed = {
                isShowingFullScreen = false
                activeRewardedDelegate = null
                rewardedSlot.clear()
                preloadRewarded()
                onDismissed?.invoke()
            },
            onFailed = { error ->
                isShowingFullScreen = false
                activeRewardedDelegate = null
                rewardedSlot.clear()
                preloadRewarded()
                listener?.onAdFailedToShow(error)
                listener?.onAdFailed(error)
                onDismissed?.invoke()
            }
        )
        activeRewardedDelegate = delegate
        ad.fullScreenContentDelegate = delegate
        val reward = ad.adReward
        ad.presentFromRootViewController(context) {
            listener?.onUserEarnedReward(reward.amount.intValue, reward.type)
            onUserEarnedReward(reward.amount.intValue, reward.type)
        }
        return true
    }

    override fun isInitialized(): Boolean = _isInitialized

    override fun initializeWithPlatformContext(context: PlatformContext, onReady: (() -> Unit)?) {
        initializeWithViewController(context, onReady = onReady)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun initializeWithContext(context: Any, onReady: (() -> Unit)?) {
        val vc = context as? UIViewController ?: run {
            println("[$TAG] initializeWithContext: expected UIViewController, got ${context::class}")
            return
        }
        initializeWithViewController(vc, onReady = onReady)
    }
}

// ---------------------------------------------------------------------------
// ObjC delegate implementations
// ---------------------------------------------------------------------------

private class InterstitialDelegate(
    private val onShown: () -> Unit,
    private val onClicked: () -> Unit,
    private val onDismissed: () -> Unit,
    private val onFailed: (AdError) -> Unit
) : NSObject(), GADFullScreenContentDelegateProtocol {

    override fun adWillPresentFullScreenContent(ad: GADFullScreenPresentingAdProtocol) {
        onShown()
    }

    override fun adDidRecordClick(ad: GADFullScreenPresentingAdProtocol) {
        onClicked()
    }

    override fun adDidDismissFullScreenContent(ad: GADFullScreenPresentingAdProtocol) {
        onDismissed()
    }

    override fun ad(
        ad: GADFullScreenPresentingAdProtocol,
        didFailToPresentFullScreenContentWithError: NSError
    ) {
        onFailed(
            AdError(
                code = didFailToPresentFullScreenContentWithError.code.toInt(),
                message = didFailToPresentFullScreenContentWithError.localizedDescription,
                type = AdType.INTERSTITIAL
            )
        )
    }
}

private class RewardedDelegate(
    private val onShown: () -> Unit,
    private val onClicked: () -> Unit,
    private val onDismissed: () -> Unit,
    private val onFailed: (AdError) -> Unit
) : NSObject(), GADFullScreenContentDelegateProtocol {

    override fun adWillPresentFullScreenContent(ad: GADFullScreenPresentingAdProtocol) {
        onShown()
    }

    override fun adDidRecordClick(ad: GADFullScreenPresentingAdProtocol) {
        onClicked()
    }

    override fun adDidDismissFullScreenContent(ad: GADFullScreenPresentingAdProtocol) {
        onDismissed()
    }

    override fun ad(
        ad: GADFullScreenPresentingAdProtocol,
        didFailToPresentFullScreenContentWithError: NSError
    ) {
        onFailed(
            AdError(
                code = didFailToPresentFullScreenContentWithError.code.toInt(),
                message = didFailToPresentFullScreenContentWithError.localizedDescription,
                type = AdType.REWARDED
            )
        )
    }
}

private class NativeAdLoaderDelegate(
    private val onLoaded: (GADNativeAd) -> Unit,
    private val onFailed: (NSError) -> Unit,
    private val onLoadFinished: (GADAdLoader) -> Unit
) : NSObject(), GADNativeAdLoaderDelegateProtocol {

    override fun adLoader(adLoader: GADAdLoader, didReceiveNativeAd: GADNativeAd) {
        onLoaded(didReceiveNativeAd)
    }

    override fun adLoader(adLoader: GADAdLoader, didFailToReceiveAdWithError: NSError) {
        onFailed(didFailToReceiveAdWithError)
    }

    override fun adLoaderDidFinishLoading(adLoader: GADAdLoader) {
        onLoadFinished(adLoader)
    }
}
