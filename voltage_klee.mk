#
# Copyright (C) 2025 The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

# Inherit from those products. Most specific first.
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)

# Inherit some common Voltage stuff.
$(call inherit-product, vendor/voltage/config/common_full_phone.mk)

# Inherit from klee device
$(call inherit-product, device/xiaomi/klee/device.mk)

# Voltage build flags
PRODUCT_CHECK_PREBUILT_MAX_PAGE_SIZE := false

# Device manufacturer
PRODUCT_DEVICE := klee
PRODUCT_NAME := voltage_klee
VOLTAGE_BUILD_TYPE := UNOFFICIAL
EXTRA_UDFPS_ANIMATIONS := true
PRODUCT_SYSTEM_NAME := klee_global
PRODUCT_VENDOR_NAME := klee_global
PRODUCT_ODM_NAME := klee_global
PRODUCT_PRODUCT_NAME := klee_global
PRODUCT_SYSTEM_EXT_NAME := klee_global
PRODUCT_BRAND := POCO
PRODUCT_MODEL := 2511FPC34G
PRODUCT_MANUFACTURER := Xiaomi

PRODUCT_BRAND_FOR_ATTESTATION := $(PRODUCT_BRAND)
PRODUCT_DEVICE_FOR_ATTESTATION := $(PRODUCT_DEVICE)
PRODUCT_MODEL_FOR_ATTESTATION := $(PRODUCT_MODEL)
PRODUCT_NAME_FOR_ATTESTATION := klee_global
PRODUCT_MANUFACTURER_FOR_ATTESTATION := $(PRODUCT_MANUFACTURER)
PRODUCT_GMS_CLIENTID_BASE := android-xiaomi

PRODUCT_BUILD_PROP_OVERRIDES += \
    BuildDesc="missi-user 16 BP2A.250605.031.A3 16OS3.1.261015.102258002.MTPEGL.S release-keys" \
    BuildFingerprint=POCO/klee_global/klee:16/BP2A.250605.031.A3/OS3.0.309.0.WPJMIXM:user/release-keys \
    DeviceName=klee \
    DeviceProduct=klee_global \
    SystemDevice=klee \
    SystemName=klee_global

PRODUCT_DEFAULT_DEV_CERTIFICATE := vendor/voltage-priv/keys/personal/releasekey
PRODUCT_MAINLINE_BLUETOOTH_SEPOLICY_DEV_CERTIFICATES := $(dir $(PRODUCT_DEFAULT_DEV_CERTIFICATE))

# Device-local build-only package override provider removes optional inherited apps.
PRODUCT_PACKAGES += KleeDebloatOverrides
