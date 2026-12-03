# The payload-crypto half of the car hop: one small shared library that carries the payload
# encryption key behind a JNI function instead of in a class constant pool.
#
# Included by shared/src/main/jni/Android.mk through VENDOR_HOP_JNI when -PvendorHopDir names this
# tree; the module name is what PayloadKey loads (System.loadLibrary("payload_crypto")).

LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := payload_crypto
LOCAL_SRC_FILES := payload_key.c
LOCAL_CFLAGS := -O2 -Wall -Wextra
include $(BUILD_SHARED_LIBRARY)
