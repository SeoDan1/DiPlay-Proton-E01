package com.nforetek.bt.aidl;

import com.nforetek.bt.aidl.INfCallbackSpp;

interface INfCommandSpp {
    boolean isSppServiceReady();
    boolean registerSppCallback(INfCallbackSpp cb);
    boolean unregisterSppCallback(INfCallbackSpp cb);
    boolean reqSppConnect(String address);
    boolean reqSppConnectbyUuid(String address, String Uuid);
    boolean reqSppDisconnect(String address);
    void reqSppConnectedDeviceAddressList();
    boolean isSppConnected(String address);
    void reqSppSendData(String address, in byte[] sppData);
    boolean RegRfcommUuid(String Uuid, int uuidlen);
}
