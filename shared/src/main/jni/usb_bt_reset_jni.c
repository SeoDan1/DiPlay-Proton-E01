#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeResetDevice(
        JNIEnv *env, jclass clazz, jint fd) {
    (void) env;
    (void) clazz;
    if (fd < 0) {
        return -EINVAL;
    }
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_RESET, (void *) 0);
    } while (rc < 0 && errno == EINTR);
    return (rc == 0) ? 0 : -errno;
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeSetConfiguration(
        JNIEnv *env, jclass clazz, jint fd, jint configuration) {
    (void) env;
    (void) clazz;
    if (fd < 0) {
        return -EINVAL;
    }
    unsigned int cfg = (unsigned int) configuration;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_SETCONFIGURATION, &cfg);
    } while (rc < 0 && errno == EINTR);
    return (rc == 0) ? 0 : -errno;
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeClaimInterface(
        JNIEnv *env, jclass clazz, jint fd, jint interface_number) {
    (void) env;
    (void) clazz;
    if (fd < 0) {
        return -EINVAL;
    }
    unsigned int iface = (unsigned int) interface_number;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface);
    } while (rc < 0 && errno == EINTR);
    return (rc == 0) ? 0 : -errno;
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeClearHalt(
        JNIEnv *env, jclass clazz, jint fd, jint endpoint_address) {
    (void) env;
    (void) clazz;
    if (fd < 0) {
        return -EINVAL;
    }
    unsigned int ep = (unsigned int) endpoint_address;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_CLEAR_HALT, &ep);
    } while (rc < 0 && errno == EINTR);
    return (rc == 0) ? 0 : -errno;
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeControlTransfer(
        JNIEnv *env, jclass clazz, jint fd,
        jint request_type, jint request, jint value, jint index,
        jbyteArray data, jint offset, jint length, jint timeout_ms) {
    (void) clazz;
    if (fd < 0 || length < 0 || offset < 0) {
        return -EINVAL;
    }
    jbyte *buf = NULL;
    if (data != NULL && length > 0) {
        jsize arr_len = (*env)->GetArrayLength(env, data);
        if (offset + length > arr_len) {
            return -EINVAL;
        }
        buf = (*env)->GetByteArrayElements(env, data, NULL);
        if (buf == NULL) {
            return -ENOMEM;
        }
    }
    struct usbdevfs_ctrltransfer ctrl;
    memset(&ctrl, 0, sizeof(ctrl));
    ctrl.bRequestType = (uint8_t) request_type;
    ctrl.bRequest = (uint8_t) request;
    ctrl.wValue = (uint16_t) value;
    ctrl.wIndex = (uint16_t) index;
    ctrl.wLength = (uint16_t) length;
    ctrl.timeout = (uint32_t) timeout_ms;
    ctrl.data = (buf != NULL) ? (void *) (buf + offset) : NULL;

    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_CONTROL, &ctrl);
    } while (rc < 0 && errno == EINTR);
    int saved_errno = errno;

    if (buf != NULL) {
        (*env)->ReleaseByteArrayElements(env, data, buf, 0);
    }
    return (rc >= 0) ? rc : -saved_errno;
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeBulkTransfer(
        JNIEnv *env, jclass clazz, jint fd,
        jint endpoint, jbyteArray data, jint offset, jint length, jint timeout_ms) {
    (void) clazz;
    if (fd < 0 || length < 0 || offset < 0) {
        return -EINVAL;
    }
    jbyte *buf = NULL;
    if (data != NULL && length > 0) {
        jsize arr_len = (*env)->GetArrayLength(env, data);
        if (offset + length > arr_len) {
            return -EINVAL;
        }
        buf = (*env)->GetByteArrayElements(env, data, NULL);
        if (buf == NULL) {
            return -ENOMEM;
        }
    }
    struct usbdevfs_bulktransfer bulk;
    memset(&bulk, 0, sizeof(bulk));
    bulk.ep = (unsigned int) endpoint;
    bulk.len = (unsigned int) length;
    bulk.timeout = (unsigned int) timeout_ms;
    bulk.data = (buf != NULL) ? (void *) (buf + offset) : NULL;

    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_BULK, &bulk);
    } while (rc < 0 && errno == EINTR);
    int saved_errno = errno;

    if (buf != NULL) {
        (*env)->ReleaseByteArrayElements(env, data, buf, 0);
    }
    return (rc >= 0) ? rc : -saved_errno;
}