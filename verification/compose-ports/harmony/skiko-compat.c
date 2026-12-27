/* Diagnostic compatibility bridge for the exact bundled Skia ICU 69.1.
 * ICU release-69-1 and SDK 72.1 uloc.h document the same ABI.
 * Do not substitute system ICU or fabricate locale values.
 */
#define _GNU_SOURCE 1
#include <unicode/uloc.h>
#include <unicode/uversion.h>
#include <dlfcn.h>
#include <hilog/log.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

_Static_assert(sizeof(UBool) == 1, "ICU UBool ABI");
_Static_assert(sizeof(UErrorCode) == 4, "ICU status ABI");

static int skia_provider(const void *symbol) {
    Dl_info info;
    if (dladdr(symbol, &info) == 0 || info.dli_fname == NULL) return 0;
    const char *name = strrchr(info.dli_fname, '/');
    return strcmp(name ? name + 1 : info.dli_fname, "libskia.so") == 0;
}

static void require_tested_provider(void) {
    UVersionInfo version = {0};
    if (!skia_provider((const void *)(uintptr_t)&uloc_getDefault) ||
        !skia_provider((const void *)(uintptr_t)&uloc_toLanguageTag) ||
        !skia_provider((const void *)(uintptr_t)&u_getVersion)) {
        OH_LOG_Print(LOG_APP, LOG_ERROR, 0x0, "ActronLocale", "unexpected ICU provider");
        abort();
    }
    u_getVersion(version);
    if (version[0] != 69 || version[1] != 1) {
        OH_LOG_Print(LOG_APP, LOG_ERROR, 0x0, "ActronLocale", "unexpected ICU version");
        abort();
    }
    OH_LOG_Print(LOG_APP, LOG_INFO, 0x0, "ActronLocale", "verified packaged Skia ICU 69.1");
}

__attribute__((visibility("default")))
const char *uloc_getDefault_skiko(void) {
    require_tested_provider();
    return uloc_getDefault();
}

__attribute__((visibility("default")))
int32_t uloc_toLanguageTag_skiko(const char *localeID, char *langtag,
                                  int32_t capacity, UBool strict, UErrorCode *err) {
    require_tested_provider();
    return uloc_toLanguageTag(localeID, langtag, capacity, strict, err);
}

/* Skiko v0.7.97 types.h: KNativePointer=void*, KFloat=float.
 * TextBlobBuilderRunHandler.cc defines shaper-prefixed symbols.
 * KBA Kotlin metadata refers to the same signatures without "shaper".
 * Forward only to the actual packaged native implementation.
 */
extern void *org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nGetFinalizer(void);
extern void *org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMake(void *text, float x, float y);
extern void *org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMakeBlob(void *handler);

static void require_skiko_provider(const void *symbol) {
    Dl_info info;
    if (dladdr(symbol, &info) == 0 || info.dli_fname == NULL) abort();
    const char *name = strrchr(info.dli_fname, '/');
    if (strcmp(name ? name + 1 : info.dli_fname, "libskikobridge.so") != 0) {
        OH_LOG_Print(LOG_APP, LOG_ERROR, 0x0, "ActronLocale", "unexpected TextBlobBuilder provider");
        abort();
    }
}

__attribute__((visibility("default")))
void *org_jetbrains_skia_TextBlobBuilderRunHandler__1nGetFinalizer(void) {
    require_skiko_provider((const void *)(uintptr_t)&org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nGetFinalizer);
    return org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nGetFinalizer();
}

__attribute__((visibility("default")))
void *org_jetbrains_skia_TextBlobBuilderRunHandler__1nMake(void *text, float x, float y) {
    require_skiko_provider((const void *)(uintptr_t)&org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMake);
    OH_LOG_Print(LOG_APP, LOG_INFO, 0x0, "ActronLocale", "verified packaged TextBlobBuilderRunHandler");
    return org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMake(text, x, y);
}

__attribute__((visibility("default")))
void *org_jetbrains_skia_TextBlobBuilderRunHandler__1nMakeBlob(void *handler) {
    require_skiko_provider((const void *)(uintptr_t)&org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMakeBlob);
    return org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1nMakeBlob(handler);
}

/* The vendor RunHandler callback interface has nullable Kotlin parameters.
 * Check the actual ICU ABI directly here and return a concrete status.
 * The default locale is read from the bundled provider, not fabricated.
 */
#include "skiko-probe.h"

int actron_skiko_locale_probe(void) {
    const char *locale = uloc_getDefault_skiko();
    if (locale == NULL) return 1;
    char tag[128] = {0};
    UErrorCode status = U_ZERO_ERROR;
    int32_t count = uloc_toLanguageTag_skiko(locale, tag, (int32_t)sizeof tag, 0, &status);
    if (U_FAILURE(status) || count <= 0 || count >= (int32_t)sizeof tag || tag[count] != '\0') return 2;

    /* Independent known language-tag conversion, not the implementation's output as an oracle. */
    char known[32] = {0};
    status = U_ZERO_ERROR;
    count = uloc_toLanguageTag_skiko("en_US", known, (int32_t)sizeof known, 1, &status);
    if (U_FAILURE(status) || count != 5 || strcmp(known, "en-US") != 0) return 3;
    OH_LOG_Print(LOG_APP, LOG_INFO, 0x0, "ActronLocale", "ICU default and known locale conversions verified");
    return 0;
}
