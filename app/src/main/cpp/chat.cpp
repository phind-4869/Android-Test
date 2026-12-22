#include <jni.h>
#include <llama.h>
#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

namespace {
struct Chat {
    llama_model *model = nullptr;
    llama_context *context = nullptr;
    llama_sampler *sampler = nullptr;
    int remaining = 256;
    ~Chat() {
        if (sampler) llama_sampler_free(sampler);
        if (context) llama_free(context);
        if (model) llama_model_free(model);
    }
};
std::once_flag backend;
std::string bytes(JNIEnv *env, jbyteArray input) {
    std::string s(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, s.size(), reinterpret_cast<jbyte *>(s.data()));
    return s;
}
void fail(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_phind_androidtest_chat_LocalChat_open(JNIEnv *env, jobject, jstring path, jbyteArray prompt) {
    std::call_once(backend, [] { llama_backend_init(); });
    const char *filename = env->GetStringUTFChars(path, nullptr);
    if (!filename) return 0;
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    auto *chat = new Chat;
    chat->model = llama_model_load_from_file(filename, params);
    env->ReleaseStringUTFChars(path, filename);
    if (!chat->model) { delete chat; fail(env, "Model loading failed"); return 0; }
    auto cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_batch = 256;
    cp.n_threads = 4;
    cp.n_threads_batch = 4;
    chat->context = llama_init_from_model(chat->model, cp);
    if (!chat->context) { delete chat; fail(env, "Context allocation failed"); return 0; }
    const auto *vocab = llama_model_get_vocab(chat->model);
    std::string text = bytes(env, prompt);
    int count = llama_tokenize(vocab, text.data(), text.size(), nullptr, 0, true, true);
    if (count < 0) count = -count;
    if (count <= 0 || count > 1792) { delete chat; fail(env, "Conversation is too long"); return 0; }
    std::vector<llama_token> tokens(count);
    count = llama_tokenize(vocab, text.data(), text.size(), tokens.data(), tokens.size(), true, true);
    if (count <= 0) { delete chat; fail(env, "Tokenization failed"); return 0; }
    for (int i = 0; i < count; i += 256) {
        if (llama_decode(chat->context, llama_batch_get_one(tokens.data() + i, std::min(256, count-i))) != 0) {
            delete chat; fail(env, "Prompt processing failed"); return 0;
        }
    }
    chat->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chat->sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chat->sampler, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(chat->sampler, llama_sampler_init_dist(42));
    return reinterpret_cast<jlong>(chat);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_phind_androidtest_chat_LocalChat_next(JNIEnv *env, jobject, jlong handle) {
    auto *chat = reinterpret_cast<Chat *>(handle);
    if (!chat || chat->remaining-- <= 0) return nullptr;
    const auto *vocab = llama_model_get_vocab(chat->model);
    llama_token token = llama_sampler_sample(chat->sampler, chat->context, -1);
    if (llama_vocab_is_eog(vocab, token)) return nullptr;
    char buffer[256];
    int n = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
    if (n < 0) { fail(env, "Token conversion failed"); return nullptr; }
    if (llama_decode(chat->context, llama_batch_get_one(&token, 1)) != 0) {
        fail(env, "Generation failed"); return nullptr;
    }
    auto result = env->NewByteArray(n);
    if (result) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<jbyte *>(buffer));
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_phind_androidtest_chat_LocalChat_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Chat *>(handle);
}
