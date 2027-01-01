#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"

#define LUA_LIMIT (24u * 1024u * 1024u)
#define WIRE_LIMIT (1024u * 1024u)

typedef struct {
    JNIEnv *env;
    jobject host;
    jmethodID dispatch;
    jmethodID poll;
    jmethodID should_break, line;
    int parse_only;
    size_t used;
    int stop;
    jbyteArray boot, source;
    const char *name;
} Context;

static void *limited_alloc(void *data, void *ptr, size_t old, size_t size) {
    Context *ctx = data;
    if (!ptr) old = 0;
    if (size == 0) {
        free(ptr);
        ctx->used -= old;
        return NULL;
    }
    if (size > LUA_LIMIT - (ctx->used - old)) return NULL;
    void *next = realloc(ptr, size);
    if (next) ctx->used = ctx->used - old + size;
    return next;
}

static Context *context(lua_State *L) {
    return *(Context **)lua_getextraspace(L);
}

static jbyteArray copy_out(JNIEnv *env, const char *src, size_t n);

// Only inspect primitives. Never invoke Lua formatters, table iterators or metatables.
static void describe_value(lua_State *L, char *dst, size_t cap) {
    switch (lua_type(L, -1)) {
        case LUA_TNUMBER:
            if (lua_isinteger(L, -1)) snprintf(dst, cap, "%lld", (long long)lua_tointeger(L, -1));
            else snprintf(dst, cap, "%.15g", (double)lua_tonumber(L, -1));
            return;
        case LUA_TBOOLEAN:
            snprintf(dst, cap, "%s", lua_toboolean(L, -1) ? "true" : "false");
            return;
        case LUA_TSTRING: {
            size_t length, i = 0, used = 0;
            const unsigned char *text = (const unsigned char *)lua_tolstring(L, -1, &length);
            dst[used++] = '"';
            for (; i < length && used + 8 < cap; ++i) {
                unsigned char c = text[i];
                if (c < 32 || c == 127) used += snprintf(dst + used, cap - used, "\\x%02X", (unsigned)c);
                else {
                    if (c == '"' || c == '\\') dst[used++] = '\\';
                    dst[used++] = (char)c;
                }
            }
            snprintf(dst + used, cap - used, "%s\"", i < length ? "..." : "");
            return;
        }
        default:
            snprintf(dst, cap, "%s", luaL_typename(L, -1));
    }
}

static jbyteArray debug_snapshot(lua_State *L, JNIEnv *env) {
    char text[12288], value[192];
    size_t used = 0;
    lua_Debug frame;
    if (!lua_checkstack(L, 2)) return NULL;
    for (int depth = 0; depth < 12 && used + 512 < sizeof(text); ++depth) {
        if (!lua_getstack(L, depth, &frame) || !lua_getinfo(L, "nSl", &frame)) break;
        const char *function = frame.name ? frame.name : (frame.what[0] == 'm' ? "main" : "?");
        used += snprintf(text + used, sizeof(text) - used, "#%d  %.80s  %s:%d\n",
                         depth, function, frame.short_src, frame.currentline);
        for (int index = 1; index <= 32 && used + 512 < sizeof(text); ++index) {
            const char *name = lua_getlocal(L, &frame, index);
            if (!name) break;
            if (name[0] != '(') {
                describe_value(L, value, sizeof(value));
                used += snprintf(text + used, sizeof(text) - used, "    %.80s = %s\n", name, value);
            }
            lua_pop(L, 1);
        }
    }
    return copy_out(env, text, used);
}

static void tick(lua_State *L, lua_Debug *ar) {
    Context *ctx = context(L);
    JNIEnv *env = ctx->env;
    // Only break inside the submitted source, excluding the bundled prelude and required modules.
    if (!ctx->stop && ar->event == LUA_HOOKLINE && ctx->line) {
        if (!lua_getinfo(L, "S", ar) || !ar->source || strcmp(ar->source, ctx->name) != 0) return;
        jboolean hit = (*env)->CallBooleanMethod(env, ctx->host, ctx->should_break, (jint)ar->currentline);
        if (!(*env)->ExceptionCheck(env) && hit) {
            jbyteArray snapshot = debug_snapshot(L, env);
            if (!(*env)->ExceptionCheck(env))
                (*env)->CallVoidMethod(env, ctx->host, ctx->line, (jint)ar->currentline, snapshot);
            if (snapshot) (*env)->DeleteLocalRef(env, snapshot);
        }
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            ctx->stop = 1;
        }
    }
    if (!ctx->stop) {
        ctx->stop = !(*env)->CallBooleanMethod(env, ctx->host, ctx->poll);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            ctx->stop = 1;
        }
    }
    if (ctx->stop) {
        // Keep cancellation sticky even inside a user pcall loop.
        lua_sethook(L, tick, LUA_MASKCOUNT, 1);
        luaL_error(L, "script stopped");
    }
}

static jbyteArray copy_out(JNIEnv *env, const char *src, size_t n) {
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)n);
    if (bytes && n) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)n, (const jbyte *)src);
    return bytes;
}

static void push_bytes(lua_State *L, jbyteArray bytes) {
    JNIEnv *env = context(L)->env;
    jsize n = (*env)->GetArrayLength(env, bytes);
    if ((size_t)n > WIRE_LIMIT) luaL_error(L, "payload too large");
    luaL_Buffer buf;
    char *dst = luaL_buffinitsize(L, &buf, (size_t)n);
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)dst);
    luaL_pushresultsize(&buf, (size_t)n);
}

static int dispatch(lua_State *L) {
    Context *ctx = context(L);
    JNIEnv *env = ctx->env;
    if (ctx->stop) return luaL_error(L, "script stopped");
    size_t n;
    const char *src = luaL_checklstring(L, 1, &n);
    if (n > WIRE_LIMIT) return luaL_error(L, "payload too large");
    jbyteArray request = copy_out(env, src, n);
    if (!request) return luaL_error(L, "JNI allocation failed");
    jbyteArray result = (jbyteArray)(*env)->CallObjectMethod(env, ctx->host, ctx->dispatch, request);
    (*env)->DeleteLocalRef(env, request);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return luaL_error(L, "host call failed");
    }
    if (!result) return luaL_error(L, "missing host response");
    push_bytes(L, result);
    (*env)->DeleteLocalRef(env, result);
    return 1;
}

static int traceback(lua_State *L) {
    const char *msg = lua_tostring(L, 1);
    luaL_traceback(L, L, msg ? msg : "Lua error", 1);
    return 1;
}

static int run(lua_State *L) {
    Context *ctx = context(L);
    if (ctx->parse_only) {
        push_bytes(L, ctx->source);
        size_t len;
        const char *code = lua_tolstring(L, -1, &len);
        if (luaL_loadbufferx(L, code, len, ctx->name, "t") != LUA_OK) return lua_error(L);
        return 0;
    }
    const luaL_Reg libs[] = {
        {LUA_GNAME, luaopen_base}, {LUA_MATHLIBNAME, luaopen_math},
        {LUA_TABLIBNAME, luaopen_table}, {LUA_STRLIBNAME, luaopen_string},
        {LUA_UTF8LIBNAME, luaopen_utf8}, {NULL, NULL}
    };
    for (const luaL_Reg *p = libs; p->name; p++) {
        luaL_requiref(L, p->name, p->func, 1);
        lua_pop(L, 1);
    }
    lua_pushcfunction(L, dispatch);
    lua_setglobal(L, "_host");
    for (int i = 0; i < 2; ++i) {
        push_bytes(L, i ? ctx->source : ctx->boot);
        size_t len;
        const char *code = lua_tolstring(L, -1, &len);
        if (luaL_loadbufferx(L, code, len, i ? ctx->name : "@spy/runtime.lua", "t") != LUA_OK)
            return lua_error(L);
        if (i) lua_sethook(L, tick, LUA_MASKCOUNT | (ctx->line ? LUA_MASKLINE : 0), 4096);
        lua_call(L, 0, 0);
        lua_pop(L, 1);
    }
    return 0;
}

JNIEXPORT jbyteArray JNICALL Java_dev_spy_runtime_LuaMachine_execute(
    JNIEnv *env, jobject host, jbyteArray boot, jbyteArray name, jbyteArray source, jboolean debug) {
    jclass cls = (*env)->GetObjectClass(env, host);
    Context ctx = {.env = env, .host = host, .boot = boot, .source = source, .parse_only = !boot};
    if (debug) {
        ctx.should_break = (*env)->GetMethodID(env, cls, "shouldBreak", "(I)Z");
        ctx.line = (*env)->GetMethodID(env, cls, "lineReached", "(I[B)V");
        if (!ctx.should_break || !ctx.line) return NULL;
    }
    ctx.dispatch = (*env)->GetMethodID(env, cls, "dispatch", "([B)[B");
    ctx.poll = (*env)->GetMethodID(env, cls, "poll", "()Z");
    if (!ctx.dispatch || !ctx.poll) return NULL;
    char filename[512] = {'@', 0};
    jsize len = (*env)->GetArrayLength(env, name);
    if (len > 510) len = 510;
    (*env)->GetByteArrayRegion(env, name, 0, len, (jbyte *)(filename + 1));
    ctx.name = filename;
    lua_State *L = lua_newstate(limited_alloc, &ctx);
    if (!L) return copy_out(env, "Lua init failed", 15);
    *(Context **)lua_getextraspace(L) = &ctx;
    lua_pushcfunction(L, traceback);
    lua_pushcfunction(L, run);
    jbyteArray error = NULL;
    if (lua_pcall(L, 0, 0, 1) != LUA_OK) {
        const char *msg = lua_tostring(L, -1);
        if (!msg) msg = "Lua execution failed";
        size_t n = strlen(msg);
        error = copy_out(env, msg, n > 4096 ? 4096 : n);
    }
    lua_close(L);
    return error;
}
