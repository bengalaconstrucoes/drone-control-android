package org.libsdl.app

// Espelho da classe original org/libsdl/app/FlySendInfo do HFunPro 1.5.75.
// Os nomes dos campos e os valores padrao sao lidos pela libmain.so via JNI
// (GetFieldID / GetIntField / GetByteArrayElements), entao precisam ser
// identicos aos do app original.
class FlySendInfo {
    var roll: Int = 128
    var pitch: Int = 128
    var accelerate: Int = 128
    var yaw: Int = 128
    var TrimRoll: Int = 32
    var TrimPitch: Int = 32
    var FastMode: Int = 1
    var CFMode: Int = 0
    var FlipMode: Int = 0
    var GpsMode: Int = 0
    var LevelCor: Int = 0
    var MagCor: Int = 0
    var LockUnlock: Int = 0
    var AutoTakeoff: Int = 0
    var AutoLand: Int = 0
    var GoHome: Int = 0
    var Stop: Int = 0
    var FollowMe: Int = 0
    var CircleFly: Int = 0
    var PointFly: Int = 0
    var Photo: Int = 0
    var Video: Int = 0
    var PTZ_H: Int = 0
    var PTZ_V: Int = 0
    var CtrlPanel: Int = 0
    var display: Int = 0
    var VisionType: Int = 0
    var SX: Int = 0
    var SY: Int = 0
    var EX: Int = 0
    var EY: Int = 0
    var VisionFollow: Int = 0
    var followDirection: Int = 0
    var followType: Int = 0
    var speedLevel: Int = 0
    var length: Int = 13
    var length2: Int = 17
    var length3: Int = 17
    var lengthA9: Int = 17
    var isSetLength: Boolean = false
    var data: ByteArray = ByteArray(13)
    var data2: ByteArray = ByteArray(17)
    var data3: ByteArray = ByteArray(17)
    var dataA9: ByteArray = ByteArray(17)
}
