#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <stddef.h>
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

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_usbbt_UsbNativeReset_nativeDetachAndProbeClaim(
        JNIEnv *env, jclass clazz, jint fd, jint interface_number) {
    (void) env;
    (void) clazz;
    if (fd < 0) {
        return -EINVAL;
    }
    struct usbdevfs_ioctl disconnect_cmd;
    disconnect_cmd.ifno = (int) interface_number;
    disconnect_cmd.ioctl_code = USBDEVFS_DISCONNECT;
    disconnect_cmd.data = NULL;
    (void) ioctl(fd, USBDEVFS_IOCTL, &disconnect_cmd);

    unsigned int iface = (unsigned int) interface_number;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface);
    } while (rc < 0 && errno == EINTR);
    if (rc == 0) {
        (void) ioctl(fd, USBDEVFS_RELEASEINTERFACE, &iface);
        return 0;
    }
    return -errno;
}