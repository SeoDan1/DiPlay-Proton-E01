package com.nforetek.bt.aidl;

interface INfCallbackSpp {
    void onSppServiceReady();
    void onSppStateChanged(String address, String deviceName, int prevState, int newState);
    void onSppErrorResponse(String address, int errorCode);
    void retSppConnectedDeviceAddressList(int totalNum, out String[] addressList, out String[] nameList);
    void onSppDataReceived(String address, in byte[] receivedData);
    void onSppSendData(String address, int length);
    void onSppAppleIapAuthenticationRequest(String address);
}
