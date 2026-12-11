#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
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