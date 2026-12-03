package android.media.audiopolicy;

import android.media.AudioAttributes;

// 只用來編譯（@SystemApi 不在公開的 android.jar 裡）；不會打包進 dex，執行時用手機上的真實類別
public class AudioMixingRule {
    public static class Builder {
        public Builder() { throw new RuntimeException("stub"); }
        public Builder addRule(AudioAttributes attrToMatch, int rule) { throw new RuntimeException("stub"); }
        public Builder addMixRule(int rule, Object property) { throw new RuntimeException("stub"); }
        public Builder excludeMixRule(int rule, Object property) { throw new RuntimeException("stub"); }
        public Builder voiceCommunicationCaptureAllowed(boolean allowed) { throw new RuntimeException("stub"); }
        public AudioMixingRule build() { throw new RuntimeException("stub"); }
    }
}
