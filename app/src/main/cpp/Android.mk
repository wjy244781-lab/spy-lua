LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := spylua
LUA := ../../../../third_party/lua
LOCAL_C_INCLUDES := $(LOCAL_PATH)/$(LUA)
LOCAL_SRC_FILES := bridge.c $(addprefix $(LUA)/, \
    lapi.c lauxlib.c lbaselib.c lcode.c lctype.c ldebug.c ldo.c ldump.c \
    lfunc.c lgc.c llex.c lmathlib.c lmem.c lobject.c lopcodes.c lparser.c \
    lstate.c lstring.c lstrlib.c ltable.c ltablib.c ltm.c lundump.c \
    lutf8lib.c lvm.c lzio.c)
LOCAL_CFLAGS := -std=c11 -fvisibility=hidden -Wall -Wextra -DLUA_USE_POSIX
LOCAL_LDLIBS := -lm
include $(BUILD_SHARED_LIBRARY)
