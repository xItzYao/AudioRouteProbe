package android.media.audiopolicy;

import android.content.Context;
import android.media.AudioRecord;
import android.os.Looper;

public class AudioPolicy {
    public AudioRecord createAudioRecordSink(AudioMix mix) { throw new RuntimeException("stub"); }
    public static class Builder {
        public Builder(Context context) { throw new RuntimeException("stub"); }
        public Builder addMix(AudioMix mix) { throw new RuntimeException("stub"); }
        public Builder setLooper(Looper looper) { throw new RuntimeException("stub"); }
        public AudioPolicy build() { throw new RuntimeException("stub"); }
    }
}
