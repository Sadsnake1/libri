LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := beads
LOCAL_SRC_FILES := bead_rows.c hearing.c
LOCAL_CFLAGS := -O3 -Wall -Wextra -Werror
ifeq ($(TARGET_ARCH),x86_64)
LOCAL_CFLAGS += -msse4.1
endif
include $(BUILD_SHARED_LIBRARY)
