package com.idata.coreapi.provider;

import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

/**
 * ต้องใช้ชื่อแพ็กเกจ/คลาสเดียวกับของ iData (com.idata.mdmpro) เพื่อแกะ binder ของ
 * iData CoreService ที่ส่งมาใน Bundle ของ content://idatacoreapi
 */
public class BinderParcelable implements Parcelable {
    public IBinder mBinder;

    public BinderParcelable(IBinder b) { mBinder = b; }
    public BinderParcelable(Parcel p) { mBinder = p.readStrongBinder(); }

    @Override public int describeContents() { return 0; }
    @Override public void writeToParcel(Parcel d, int flags) { d.writeStrongBinder(mBinder); }

    public static final Creator<BinderParcelable> CREATOR = new Creator<BinderParcelable>() {
        public BinderParcelable createFromParcel(Parcel p) { return new BinderParcelable(p); }
        public BinderParcelable[] newArray(int n) { return new BinderParcelable[n]; }
    };
}
