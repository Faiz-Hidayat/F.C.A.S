#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "quickjs.h"

typedef struct {
    JSRuntime *runtime;
    JSContext *context;
    JNIEnv *env;
    jobject host;
    jmethodID read_asset;
    jmethodID dispatch;
    int64_t deadline;
} Policy;

static int64_t milliseconds(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

static int overdue(JSRuntime *runtime, void *opaque) {
    Policy *policy = opaque;
    return milliseconds() >= policy->deadline;
}

static JSValue dispatch(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv) {
    Policy *policy = JS_GetContextOpaque(ctx);
    JNIEnv *env = policy->env;
    if (argc != 2 || !JS_IsString(argv[0]) || !JS_IsString(argv[1]))
        return JS_ThrowTypeError(ctx, "Expected an operation and JSON arguments");
    const char *operation = JS_ToCString(ctx, argv[0]);
    if (!operation) return JS_EXCEPTION;
    size_t length;
    const char *arguments = JS_ToCStringLen(ctx, &length, argv[1]);
    jstring name = (*env)->NewStringUTF(env, operation);
    jbyteArray input = NULL;
    jbyteArray output = NULL;
    if (arguments && length <= 3 * 1024 * 1024 && name) {
        input = (*env)->NewByteArray(env, (jsize)length);
        if (input) {
            (*env)->SetByteArrayRegion(env, input, 0, (jsize)length, (const jbyte *)arguments);
            if (!(*env)->ExceptionCheck(env))
                output = (*env)->CallObjectMethod(env, policy->host, policy->dispatch, name, input);
        }
    }
    JS_FreeCString(ctx, operation);
    if (arguments) JS_FreeCString(ctx, arguments);
    JSValue result = JS_UNDEFINED;
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        result = JS_ThrowInternalError(ctx, "Policy bridge request failed");
    } else if (!input) {
        result = JS_ThrowRangeError(ctx, "Policy bridge input is too large");
    } else if (output) {
        const jsize count = (*env)->GetArrayLength(env, output);
        jbyte *bytes = (*env)->GetByteArrayElements(env, output, NULL);
        if (bytes) {
            result = JS_NewStringLen(ctx, (const char *)bytes, (size_t)count);
            (*env)->ReleaseByteArrayElements(env, output, bytes, JNI_ABORT);
        } else {
            (*env)->ExceptionClear(env);
            result = JS_ThrowOutOfMemory(ctx);
        }
    }
    (*env)->DeleteLocalRef(env, output);
    (*env)->DeleteLocalRef(env, input);
    (*env)->DeleteLocalRef(env, name);
    return result;
}

static JSModuleDef *load_module(JSContext *ctx, const char *path, void *opaque) {
    Policy *policy = opaque;
    JNIEnv *env = policy->env;
    char url[512];
    if (snprintf(url, sizeof(url), "file:///%s", path) >= (int)sizeof(url)) {
        JS_ThrowReferenceError(ctx, "Module path is too long");
        return NULL;
    }
    jstring name = (*env)->NewStringUTF(env, path);
    jbyteArray asset = name ? (*env)->CallObjectMethod(env, policy->host, policy->read_asset, name) : NULL;
    (*env)->DeleteLocalRef(env, name);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (!asset) {
        JS_ThrowReferenceError(ctx, "Policy asset unavailable: %s", path);
        return NULL;
    }

    const jsize count = (*env)->GetArrayLength(env, asset);
    jbyte *bytes = (*env)->GetByteArrayElements(env, asset, NULL);
    char *source = bytes ? malloc((size_t)count + 1) : NULL;
    if (source) {
        memcpy(source, bytes, (size_t)count);
        source[count] = '\0';
    }
    if (bytes) (*env)->ReleaseByteArrayElements(env, asset, bytes, JNI_ABORT);
    (*env)->DeleteLocalRef(env, asset);
    if (!source) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        JS_ThrowOutOfMemory(ctx);
        return NULL;
    }
    JSValue value = JS_Eval(ctx, source, (size_t)count, path, JS_EVAL_TYPE_MODULE | JS_EVAL_FLAG_COMPILE_ONLY);
    free(source);
    if (JS_IsException(value)) return NULL;
    JSModuleDef *module = JS_VALUE_GET_PTR(value);
    JSValue meta = JS_GetImportMeta(ctx, module);
    if (JS_IsException(meta) || JS_SetPropertyStr(ctx, meta, "url", JS_NewString(ctx, url)) < 0)
        module = NULL;
    JS_FreeValue(ctx, meta);
    JS_FreeValue(ctx, value);
    return module;
}

JNIEXPORT jlong JNICALL Java_id_fcas_core_PolicyRuntime_nativeOpen(JNIEnv *env, jobject host) {
    Policy *policy = calloc(1, sizeof(*policy));
    if (!policy) return 0;
    policy->runtime = JS_NewRuntime();
    if (policy->runtime) {
        JS_SetMemoryLimit(policy->runtime, 64 * 1024 * 1024);
        JS_SetMaxStackSize(policy->runtime, 1024 * 1024);
        policy->context = JS_NewContext(policy->runtime);
    }
    if (!policy->context) {
        if (policy->runtime) JS_FreeRuntime(policy->runtime);
        free(policy);
        return 0;
    }
    policy->host = (*env)->NewGlobalRef(env, host);
    jclass type = (*env)->GetObjectClass(env, host);
    policy->read_asset = (*env)->GetMethodID(env, type, "readModule", "(Ljava/lang/String;)[B");
    policy->dispatch = (*env)->GetMethodID(env, type, "dispatch", "(Ljava/lang/String;[B)[B");
    (*env)->DeleteLocalRef(env, type);
    JS_SetContextOpaque(policy->context, policy);
    JS_SetModuleLoaderFunc(policy->runtime, NULL, load_module, policy);
    JS_SetInterruptHandler(policy->runtime, overdue, policy);
    JSValue global = JS_GetGlobalObject(policy->context);
    JS_SetPropertyStr(policy->context, global, "fcasNative", JS_NewCFunction(policy->context, dispatch, "fcasNative", 2));
    JS_FreeValue(policy->context, global);
    return (jlong)(intptr_t)policy;
}

JNIEXPORT jstring JNICALL Java_id_fcas_core_PolicyRuntime_nativeEvaluate(
        JNIEnv *env, jobject host, jlong handle, jstring script) {
    Policy *policy = (Policy *)(intptr_t)handle;
    policy->env = env;
    policy->deadline = milliseconds() + 10000;
    const char *source = (*env)->GetStringUTFChars(env, script, NULL);
    if (!source) return NULL;
    JSContext *error_context = policy->context;
    JSValue value = JS_Eval(policy->context, source, (size_t)(*env)->GetStringUTFLength(env, script),
                            "fcas-policy", JS_EVAL_TYPE_GLOBAL);
    (*env)->ReleaseStringUTFChars(env, script, source);
    int status = JS_IsException(value) ? -1 : 0;
    JS_FreeValue(policy->context, value);
    if (status == 0) {
        do {
            if (overdue(policy->runtime, policy))
                return (*env)->NewStringUTF(env, "Policy evaluation timed out");
            status = JS_ExecutePendingJob(policy->runtime, &error_context);
        } while (status > 0);
    }
    if (status == 0) return NULL;
    JSValue error = JS_GetException(error_context);
    const char *message = JS_ToCString(error_context, error);
    jstring failure = (*env)->NewStringUTF(env, message ? message : "Policy evaluation failed");
    if (message) JS_FreeCString(error_context, message);
    JS_FreeValue(error_context, error);
    return failure;
}

JNIEXPORT void JNICALL Java_id_fcas_core_PolicyRuntime_nativeClose(JNIEnv *env, jobject host, jlong handle) {
    Policy *policy = (Policy *)(intptr_t)handle;
    JS_FreeContext(policy->context);
    JS_FreeRuntime(policy->runtime);
    (*env)->DeleteGlobalRef(env, policy->host);
    free(policy);
}
