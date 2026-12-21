package kr.co.juooy.ads

import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.RequestConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals

class RequestConfigurationTest {

    @Test
    fun `test mode keeps the app's age and rating settings`() {
        val appConfig = RequestConfiguration.Builder()
            .setTagForChildDirectedTreatment(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_TRUE)
            .setTagForUnderAgeOfConsent(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_TRUE)
            .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_G)
            .build()

        val result = withTestDevice(appConfig)

        assertEquals(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_TRUE, result.tagForChildDirectedTreatment)
        assertEquals(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_TRUE, result.tagForUnderAgeOfConsent)
        assertEquals(RequestConfiguration.MAX_AD_CONTENT_RATING_G, result.maxAdContentRating)
        assertEquals(listOf(AdRequest.DEVICE_ID_EMULATOR), result.testDeviceIds)
    }

    @Test
    fun `test mode keeps the app's own test devices`() {
        val appConfig = RequestConfiguration.Builder().setTestDeviceIds(listOf("PHONE_1")).build()

        assertEquals(listOf("PHONE_1", AdRequest.DEVICE_ID_EMULATOR), withTestDevice(appConfig).testDeviceIds)
        assertEquals(listOf("PHONE_1", AdRequest.DEVICE_ID_EMULATOR), withTestDevice(withTestDevice(appConfig)).testDeviceIds)
    }
}
