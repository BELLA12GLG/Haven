package com.arcturus.haven.ui;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

/** Activity-scoped state shared by the main screen and its profile list fragments. */
public final class MainUiViewModel extends ViewModel {
    private final MutableLiveData<String> mSearchQuery = new MutableLiveData<>("");
    private final MutableLiveData<RefreshRequest> mRefreshRequests = new MutableLiveData<>();

    public LiveData<String> searchQuery() {
        return mSearchQuery;
    }

    public LiveData<RefreshRequest> refreshRequests() {
        return mRefreshRequests;
    }

    public void setSearchQuery(String query) {
        mSearchQuery.setValue(query);
    }

    public void refreshApps(boolean remoteProfile) {
        mRefreshRequests.setValue(new RefreshRequest(remoteProfile));
    }

    public static final class RefreshRequest {
        private final boolean mRemoteProfile;
        private boolean mHandled;

        private RefreshRequest(boolean remoteProfile) {
            mRemoteProfile = remoteProfile;
        }

        public boolean isRemoteProfile() {
            return mRemoteProfile;
        }

        public synchronized boolean markHandled() {
            if (mHandled) {
                return false;
            }
            mHandled = true;
            return true;
        }
    }
}
