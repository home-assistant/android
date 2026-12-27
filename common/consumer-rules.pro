# kotlinx.serialization resolves serializers reflectively at runtime (KType-based lookup, e.g. in
# the WebSocket layer), so R8 cannot trace which serializers get decoded and strips `deserialize`
# from the ones it believes are encode-only, crashing on the first decoded message.
# Keep the generated serializers of all our modules whole.
-keep,includedescriptorclasses class io.homeassistant.companion.**$$serializer { *; }

# MonitoringManager hands this class to BeaconManager.setRssiFilterImplClass and the beacon library
# instantiates it reflectively, so R8 sees no constructor call and strips the constructor and the
# filter itself. The library then silently falls back to its own RSSI filter.
-keep class io.homeassistant.companion.android.common.bluetooth.ble.KalmanFilter {
    public <init>();
}
