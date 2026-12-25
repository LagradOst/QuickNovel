package com.lagradost.quicknovel.util

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.providers.AllNovelProvider
import com.lagradost.quicknovel.providers.AnnasArchive
import com.lagradost.quicknovel.providers.ArNoProvider
import com.lagradost.quicknovel.providers.AsianNovelProvider
import com.lagradost.quicknovel.providers.AsuraScansProvider
import com.lagradost.quicknovel.providers.BdBooksPovider
import com.lagradost.quicknovel.providers.BrightNovelProvider
import com.lagradost.quicknovel.providers.CentralNovelProvider
import com.lagradost.quicknovel.providers.ChikariProvider
import com.lagradost.quicknovel.providers.DeadlyTranslationsProvider
import com.lagradost.quicknovel.providers.DevilNovelsProvider
import com.lagradost.quicknovel.providers.ChrysanthemumGardenProvider
import com.lagradost.quicknovel.providers.FanMtlnProvider
import com.lagradost.quicknovel.providers.FaqWikiProvider
import com.lagradost.quicknovel.providers.FenrirRealProvider
import com.lagradost.quicknovel.providers.FreewebnovelProvider
import com.lagradost.quicknovel.providers.GalaxyNovelsProvider
import com.lagradost.quicknovel.providers.GraycityProvider
import com.lagradost.quicknovel.providers.GutenbergProvider
import com.lagradost.quicknovel.providers.HiraethTranslationProvider
import com.lagradost.quicknovel.providers.IndoWebNovelProvider
import com.lagradost.quicknovel.providers.LnoriProvider
import com.lagradost.quicknovel.providers.KolNovelProvider
import com.lagradost.quicknovel.providers.LibReadProvider
import com.lagradost.quicknovel.providers.LightNovelToProvider
import com.lagradost.quicknovel.providers.LightNovelTranslationsProvider
import com.lagradost.quicknovel.providers.LnMTLProvider
import com.lagradost.quicknovel.providers.LuxonScansProvider
import com.lagradost.quicknovel.providers.MeioNovelProvider
import com.lagradost.quicknovel.providers.MtlNovelProvider
import com.lagradost.quicknovel.providers.NoBadNovelProvider
import com.lagradost.quicknovel.providers.NovLoveProvider
import com.lagradost.quicknovel.providers.NovelBinProvider
import com.lagradost.quicknovel.providers.NovelBuddyProvider
import com.lagradost.quicknovel.providers.NovelFireProvider
import com.lagradost.quicknovel.providers.NovelFranceProvider
import com.lagradost.quicknovel.providers.NovelFullNETProvider
import com.lagradost.quicknovel.providers.NovelFullProvider
import com.lagradost.quicknovel.providers.NovelaEnEspanolProvider
import com.lagradost.quicknovel.providers.NovelLightProvider
import com.lagradost.quicknovel.providers.NovelManiaProvider
import com.lagradost.quicknovel.providers.NovelPhoenixProvider
import com.lagradost.quicknovel.providers.NovelasLigerasProvider
import com.lagradost.quicknovel.providers.PawReadProver
import com.lagradost.quicknovel.providers.PlanetaEpubProvider
import com.lagradost.quicknovel.providers.QuanbenProvider
import com.lagradost.quicknovel.providers.RanobeHubProvider
import com.lagradost.quicknovel.providers.RanobesProvider
import com.lagradost.quicknovel.providers.RanovelProvider
import com.lagradost.quicknovel.providers.ReadNovelFullProvider
import com.lagradost.quicknovel.providers.ReadOnlineFreeBookProvider
import com.lagradost.quicknovel.providers.ReadfromnetProvider
import com.lagradost.quicknovel.providers.ReadhiveProvider
import com.lagradost.quicknovel.providers.RedditProvider
import com.lagradost.quicknovel.providers.RewayatProvider
import com.lagradost.quicknovel.providers.RoyalRoadProvider
import com.lagradost.quicknovel.providers.SakuraNovelProvider
import com.lagradost.quicknovel.providers.ScribblehubProvider
import com.lagradost.quicknovel.providers.ScrollersPubProvider
import com.lagradost.quicknovel.providers.SkyNovelsProvider
import com.lagradost.quicknovel.providers.MvlempyrProvider
import com.lagradost.quicknovel.providers.OneZeroOneKksProvider
import com.lagradost.quicknovel.providers.Shuba69Provider
import com.lagradost.quicknovel.providers.SonicMTLProvider
import com.lagradost.quicknovel.providers.SyosetuProvider
import com.lagradost.quicknovel.providers.TuNovelaLigeraProvider
import com.lagradost.quicknovel.providers.WattpadProvider
import com.lagradost.quicknovel.providers.WtrLabProvider
import com.lagradost.quicknovel.providers.WebNovelProvider
import com.lagradost.quicknovel.providers.WuxiaBoxProvider
import com.lagradost.quicknovel.providers.WuxiaClickProvider
import com.lagradost.quicknovel.providers.WuxiaWorldProvider
import com.lagradost.quicknovel.util.Coroutines.ioSafe

class Apis {
    companion object {
        val apis: List<MainAPI> = arrayOf(
            //AllProvider(),
            //AllNovelProvider, //now is NovelFull
            //AnnasArchive,
            //ArNoProvider,
            AsianNovelProvider,
            AsuraScansProvider,
            //AzynovelProvider(), // dont exist anymore
            //BestLightNovelProvider(), //dont exist anymore
            BrightNovelProvider,
            BdBooksPovider,
            CentralNovelProvider,
            //ChrysanthemumGardenProvider, //is dead
            ChikariProvider,
            //ComrademaoProvider(), // domain sold/down?
            DeadlyTranslationsProvider,
            DevilNovelsProvider,
            //EfremnetProvider(), // domain is expired
            //EngNovelProvider(),
            FanMtlnProvider,
            FaqWikiProvider,
            FenrirRealProvider,
            FreewebnovelProvider,
            //GraycityProvider, //domain dead
            GalaxyNovelsProvider,
            GutenbergProvider,
            HiraethTranslationProvider,
            IndoWebNovelProvider,
            KolNovelProvider,
            LibReadProvider,
            //LightNovelPubProvider(), // Got cloudflare, but probably bypassable
            LightNovelToProvider,
            LightNovelTranslationsProvider,
           // LightNovelWorldProvider(), // Replaced with chikari.moe
            LnoriProvider,
            LnMTLProvider,
            LuxonScansProvider,
            //MeioNovelProvider,
            //MNovelFreeProvider(), // same as NovelFullVipProvider
            MtlNovelProvider,
            NoBadNovelProvider,
            NovelasLigerasProvider,
            NovelBinProvider,
            NovelBuddyProvider,
            NovelFireProvider,
            NovelFullNETProvider,
            NovelFullProvider,
            NovelLightProvider,
            NovelaEnEspanolProvider,
            NovelManiaProvider,
            NovelFranceProvider,
            //NovelPassionProvider(), // Site gone
            //NovelsOnlineProvider(), // not working
            //NovLoveProvider,
            NovelPhoenixProvider,
            PawReadProver,
            //PlanetaEpubProvider(), //not working
            QuanbenProvider,
            RanobesProvider,
            //RanovelProvider,
            RanobeHubProvider,
            //RanobesProvider(),
            //ReadAnyBookProvider(), // Books locked behind login
            ReadfromnetProvider,
            ReadhiveProvider,
            //ReadLightNovelProvider(), // NOT WORKING?
            ReadNovelFullProvider,
            ReadOnlineFreeBookProvider,
            RewayatProvider,
            RoyalRoadProvider,
            SakuraNovelProvider, // cloudflare?
            ScribblehubProvider,
            ScrollersPubProvider,
            SyosetuProvider,
            SkyNovelsProvider,
            MvlempyrProvider,
            OneZeroOneKksProvider,
            Shuba69Provider,
            SonicMTLProvider,
            TuNovelaLigeraProvider,
            WattpadProvider,
            WtrLabProvider,
            WebNovelProvider,
            WuxiaBoxProvider,
            WuxiaClickProvider,
            WuxiaWorldProvider,
            //WuxiaWorldOnlineProvider(), // Site does not work
            //WuxiaWorldSiteProvider(),
        ).sortedBy { it.name }

        fun getApiFromName(name: String): APIRepository {
            return getApiFromNameOrNull(name) ?: APIRepository(apis[1])
        }

        fun getApiFromNameNull(apiName: String?): MainAPI? {
            for (api in apis) {
                if (apiName == api.name)
                    return api
            }
            return null
        }

        fun getApiFromNameOrNull(name: String): APIRepository? {
            for (a in apis) {
                if (a.name == name) {
                    return APIRepository(a)
                }
            }
            if (name == RedditProvider.name) return APIRepository(RedditProvider)
            return null
        }

        fun printProviders() {
            /*
            var str = ""
            for (api in apis) {
                str += "- ${api.mainUrl}\n"
            }
            println(str)

            var str2 = ""
            for (api in apis) {
                val url = api.mainUrl.toUri()
                str2 += "                <data\n" +
                        "                        android:scheme=\"${url.scheme}\"\n" +
                        "                        android:host=\"${url.host}\"\n" +
                        "                        android:pathPrefix=\"/\" />"
            }
            println(str2)

            testProviders()*/
        }

        fun testProviders() = ioSafe {
            val TAG = "APITEST"
            apis.amap { api ->
                try {
                    var result: List<SearchResponse>? = null
                    for (x in arrayOf("my", "hello", "over", "guy")) {
                        result = api.search(x)
                        if (!result.isNullOrEmpty()) {
                            break
                        }
                    }

                    assert(!result.isNullOrEmpty()) {
                        "Invalid search response from ${api.name}"
                    }

                    val loadResult = api.load(result!![0].url)
                    assert(loadResult != null) {
                        "Invalid load response from ${api.name}"
                    }
                    if (loadResult is StreamResponse) {
                        assert(loadResult.data.isNotEmpty()) {
                            "Invalid StreamResponse (no chapters) from ${api.name}"
                        }
                        val html = api.loadHtml(loadResult.data[0].url)
                        assert(html != null) {
                            "Invalid html (null) from ${api.name}"
                        }
                    }

                    if (api.hasMainPage) {
                        val response = api.loadMainPage(
                            1,
                            api.mainCategories.firstOrNull()?.second,
                            api.orderBys.firstOrNull()?.second,
                            api.tags.firstOrNull()?.second
                        )
                        assert(response.list.isNotEmpty()) {
                            "Invalid (empty) loadMainPage list from ${api.name}"
                        }
                    }

                    Log.v(TAG, "Valid response from ${api.name}")
                } catch (t: Throwable) {
                    Log.e(TAG, "Invalid response from ${api.name}, got $t")
                }
            }
        }

        fun Context.getApiSettings(): HashSet<String> {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(this)

            val hashSet = HashSet<String>()
            hashSet.addAll(apis.map { it.name })

            val set = settingsManager.getStringSet(
                this.getString(R.string.search_providers_list_key),
                hashSet
            )?.toHashSet() ?: hashSet

            val activeLangs = getApiProviderLangSettings()
            val list = HashSet<String>()
            for (name in set) {
                val api = getApiFromNameNull(name) ?: continue
                if (activeLangs.contains(api.lang)) {
                    list.add(name)
                }
            }
            if (list.isEmpty()) return hashSet
            return list
        }

        fun getApiProviderLangSettings(): HashSet<String> {
            return activity?.getApiProviderLangSettings() ?: hashSetOf()
        }

        fun Context.getApiProviderLangSettings(): HashSet<String> {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(this)
            val hashSet = HashSet<String>()
            hashSet.add("en") // def is only en
            val list = settingsManager.getStringSet(
                this.getString(R.string.provider_lang_key),
                hashSet.toMutableSet()
            )

            if (list.isNullOrEmpty()) return hashSet
            return list.toHashSet()
        }
    }
}
