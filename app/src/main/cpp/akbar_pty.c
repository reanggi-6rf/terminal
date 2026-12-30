#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#include <pty.h>
#define LOG_TAG "AkbarPtyNative"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <pty.h>
#define LOGE(...) ((void)0)
#endif

#define MAX_PTY_SESSIONS 32
#define EXIT_CODE_RUNNING (-1000)
#define EXIT_CODE_INVALID (-1001)

typedef struct {
    int active;
    int master_fd;
    pid_t child_pid;
    int exit_code;
    int exited;
} PtySessionSlot;

static pthread_mutex_t g_sessions_lock = PTHREAD_MUTEX_INITIALIZER;
static PtySessionSlot g_sessions[MAX_PTY_SESSIONS];

static char **jstring_array_to_c(JNIEnv *env, jobjectArray array, int *out_len) {
    if (array == NULL) {
        *out_len = 0;
        return NULL;
    }
    jsize count = (*env)->GetArrayLength(env, array);
    char **result = (char **)calloc((size_t)count + 1, sizeof(char *));
    if (result == NULL) {
        *out_len = 0;
        return NULL;
    }
    for (jsize i = 0; i < count; i++) {
        jstring item = (jstring)(*env)->GetObjectArrayElement(env, array, i);
        if (item == NULL) {
            result[i] = strdup("");
            continue;
        }
        const char *utf = (*env)->GetStringUTFChars(env, item, NULL);
        result[i] = utf ? strdup(utf) : strdup("");
        if (utf) (*env)->ReleaseStringUTFChars(env, item, utf);
        (*env)->DeleteLocalRef(env, item);
    }
    result[count] = NULL;
    *out_len = (int)count;
    return result;
}

static void free_c_string_array(char **arr, int count) {
    if (!arr) return;
    for (int i = 0; i < count; i++) {
        free(arr[i]);
    }
    free(arr);
}

static int allocate_slot_locked(void) {
    for (int i = 0; i < MAX_PTY_SESSIONS; i++) {
        if (!g_sessions[i].active) {
            memset(&g_sessions[i], 0, sizeof(PtySessionSlot));
            g_sessions[i].master_fd = -1;
            g_sessions[i].child_pid = -1;
            g_sessions[i].exit_code = EXIT_CODE_RUNNING;
            g_sessions[i].active = 1;
            return i;
        }
    }
    return -1;
}

static void update_exit_status_locked(PtySessionSlot *slot) {
    if (!slot || !slot->active || slot->exited || slot->child_pid <= 0) return;
    int status = 0;
    pid_t res = waitpid(slot->child_pid, &status, WNOHANG);
    if (res == slot->child_pid) {
        slot->exited = 1;
        if (WIFEXITED(status)) {
            slot->exit_code = WEXITSTATUS(status);
        } else if (WIFSIGNALED(status)) {
            slot->exit_code = 128 + WTERMSIG(status);
        } else {
            slot->exit_code = -1;
        }
    } else if (res < 0 && errno == ECHILD) {
        slot->exited = 1;
        slot->exit_code = -1;
    }
}

static jint pty_create_session_impl(
    JNIEnv *env,
    jstring jcmd,
    jobjectArray jargs,
    jstring jcwd,
    jobjectArray jenv,
    jint rows,
    jint cols
) {
    if (jcmd == NULL) return -1;

    const char *cmd = (*env)->GetStringUTFChars(env, jcmd, NULL);
    if (cmd == NULL) return -1;

    const char *cwd = NULL;
    if (jcwd != NULL) {
        cwd = (*env)->GetStringUTFChars(env, jcwd, NULL);
    }

    int args_len = 0;
    char **args = jstring_array_to_c(env, jargs, &args_len);
    int env_len = 0;
    char **envp = jstring_array_to_c(env, jenv, &env_len);

    char **argv = (char **)calloc((size_t)args_len + 2, sizeof(char *));
    if (!argv) {
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        free_c_string_array(args, args_len);
        free_c_string_array(envp, env_len);
        return -1;
    }
    argv[0] = strdup(cmd);
    for (int i = 0; i < args_len; i++) {
        argv[i + 1] = strdup(args[i]);
    }
    argv[args_len + 1] = NULL;

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);

    int master_fd = -1;
    int slave_fd = -1;
    if (openpty(&master_fd, &slave_fd, NULL, NULL, &ws) != 0) {
        LOGE("openpty failed: %s", strerror(errno));
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        free_c_string_array(argv, args_len + 1);
        free_c_string_array(args, args_len);
        free_c_string_array(envp, env_len);
        return -2;
    }

    pthread_mutex_lock(&g_sessions_lock);
    int session_id = allocate_slot_locked();
    pthread_mutex_unlock(&g_sessions_lock);

    if (session_id < 0) {
        close(master_fd);
        close(slave_fd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        free_c_string_array(argv, args_len + 1);
        free_c_string_array(args, args_len);
        free_c_string_array(envp, env_len);
        return -3;
    }

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork failed: %s", strerror(errno));
        close(master_fd);
        close(slave_fd);
        pthread_mutex_lock(&g_sessions_lock);
        g_sessions[session_id].active = 0;
        pthread_mutex_unlock(&g_sessions_lock);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        free_c_string_array(argv, args_len + 1);
        free_c_string_array(args, args_len);
        free_c_string_array(envp, env_len);
        return -4;
    }

    if (pid == 0) {
        // Child process: attach slave PTY as controlling terminal
        close(master_fd);
        setsid();
        ioctl(slave_fd, TIOCSCTTY, 0);
        dup2(slave_fd, STDIN_FILENO);
        dup2(slave_fd, STDOUT_FILENO);
        dup2(slave_fd, STDERR_FILENO);
        if (slave_fd > STDERR_FILENO) {
            close(slave_fd);
        }

        if (cwd != NULL && cwd[0] != '\0') {
            chdir(cwd);
        }

        // Restore default signal handlers for interactive child
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        signal(SIGTSTP, SIG_DFL);

        if (envp != NULL && env_len > 0) {
            execve(cmd, argv, envp);
        } else {
            execv(cmd, argv);
        }
        _exit(127);
    }

    // Parent process
    close(slave_fd);
    int flags = fcntl(master_fd, F_GETFD);
    if (flags >= 0) fcntl(master_fd, F_SETFD, flags | FD_CLOEXEC);

    pthread_mutex_lock(&g_sessions_lock);
    g_sessions[session_id].master_fd = master_fd;
    g_sessions[session_id].child_pid = pid;
    pthread_mutex_unlock(&g_sessions_lock);

    if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
    (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
    free_c_string_array(argv, args_len + 1);
    free_c_string_array(args, args_len);
    free_c_string_array(envp, env_len);

    return (jint)session_id;
}

static jint pty_write_impl(JNIEnv *env, jint session_id, jbyteArray data, jint length) {
    if (session_id < 0 || session_id >= MAX_PTY_SESSIONS || data == NULL || length <= 0) return -1;

    pthread_mutex_lock(&g_sessions_lock);
    int fd = g_sessions[session_id].active ? g_sessions[session_id].master_fd : -1;
    pthread_mutex_unlock(&g_sessions_lock);
    if (fd < 0) return -1;

    jsize arr_len = (*env)->GetArrayLength(env, data);
    if (length > arr_len) length = arr_len;
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) return -1;

    ssize_t written = write(fd, bytes, (size_t)length);
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return (jint)written;
}

static jint pty_read_impl(JNIEnv *env, jint session_id, jbyteArray buffer, jint max_length) {
    if (session_id < 0 || session_id >= MAX_PTY_SESSIONS || buffer == NULL || max_length <= 0) return -1;

    pthread_mutex_lock(&g_sessions_lock);
    int fd = g_sessions[session_id].active ? g_sessions[session_id].master_fd : -1;
    pthread_mutex_unlock(&g_sessions_lock);
    if (fd < 0) return -1;

    jsize arr_len = (*env)->GetArrayLength(env, buffer);
    if (max_length > arr_len) max_length = arr_len;
    jbyte *buf = (*env)->GetByteArrayElements(env, buffer, NULL);
    if (!buf) return -1;

    ssize_t n = read(fd, buf, (size_t)max_length);
    if (n < 0 && errno == EIO) {
        // Slave PTY closed — normal EOF on Linux/Android
        n = 0;
    }
    (*env)->ReleaseByteArrayElements(env, buffer, buf, (n > 0) ? 0 : JNI_ABORT);
    return (jint)n;
}

static jint pty_resize_impl(jint session_id, jint rows, jint cols) {
    if (session_id < 0 || session_id >= MAX_PTY_SESSIONS) return -1;
    if (rows <= 0 || cols <= 0) return -1;

    pthread_mutex_lock(&g_sessions_lock);
    int fd = g_sessions[session_id].active ? g_sessions[session_id].master_fd : -1;
    pid_t pid = g_sessions[session_id].active ? g_sessions[session_id].child_pid : -1;
    pthread_mutex_unlock(&g_sessions_lock);
    if (fd < 0) return -1;

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)rows;
    ws.ws_col = (unsigned short)cols;
    int rc = ioctl(fd, TIOCSWINSZ, &ws);
    if (rc == 0 && pid > 0) {
        kill(pid, SIGWINCH);
    }
    return (jint)rc;
}

static void pty_close_impl(jint session_id) {
    if (session_id < 0 || session_id >= MAX_PTY_SESSIONS) return;

    pthread_mutex_lock(&g_sessions_lock);
    PtySessionSlot *slot = &g_sessions[session_id];
    if (!slot->active) {
        pthread_mutex_unlock(&g_sessions_lock);
        return;
    }
    int fd = slot->master_fd;
    pid_t pid = slot->child_pid;
    slot->master_fd = -1;
    pthread_mutex_unlock(&g_sessions_lock);

    if (fd >= 0) close(fd);
    if (pid > 0) {
        kill(-pid, SIGHUP);
        kill(pid, SIGTERM);
        int status = 0;
        usleep(100000);
        if (waitpid(pid, &status, WNOHANG) == 0) {
            kill(pid, SIGKILL);
            waitpid(pid, &status, 0);
        }
    }

    pthread_mutex_lock(&g_sessions_lock);
    slot->child_pid = -1;
    slot->exited = 1;
    slot->active = 0;
    pthread_mutex_unlock(&g_sessions_lock);
}

static jint pty_get_exit_code_impl(jint session_id) {
    if (session_id < 0 || session_id >= MAX_PTY_SESSIONS) return EXIT_CODE_INVALID;

    pthread_mutex_lock(&g_sessions_lock);
    PtySessionSlot *slot = &g_sessions[session_id];
    if (!slot->active && !slot->exited) {
        pthread_mutex_unlock(&g_sessions_lock);
        return EXIT_CODE_INVALID;
    }
    update_exit_status_locked(slot);
    jint code = slot->exited ? (jint)slot->exit_code : EXIT_CODE_RUNNING;
    pthread_mutex_unlock(&g_sessions_lock);
    return code;
}

// JNI bindings for com.example.shell.NativePtyBridge (active root app)
JNIEXPORT jint JNICALL
Java_com_example_shell_NativePtyBridge_nativeCreateSession(
    JNIEnv *env, jobject thiz, jstring cmd, jobjectArray args, jstring cwd, jobjectArray envp, jint rows, jint cols) {
    (void)thiz;
    return pty_create_session_impl(env, cmd, args, cwd, envp, rows, cols);
}

JNIEXPORT jint JNICALL
Java_com_example_shell_NativePtyBridge_nativeWrite(
    JNIEnv *env, jobject thiz, jint session_id, jbyteArray data, jint length) {
    (void)thiz;
    return pty_write_impl(env, session_id, data, length);
}

JNIEXPORT jint JNICALL
Java_com_example_shell_NativePtyBridge_nativeRead(
    JNIEnv *env, jobject thiz, jint session_id, jbyteArray buffer, jint max_length) {
    (void)thiz;
    return pty_read_impl(env, session_id, buffer, max_length);
}

JNIEXPORT jint JNICALL
Java_com_example_shell_NativePtyBridge_nativeResize(
    JNIEnv *env, jobject thiz, jint session_id, jint rows, jint cols) {
    (void)env; (void)thiz;
    return pty_resize_impl(session_id, rows, cols);
}

JNIEXPORT void JNICALL
Java_com_example_shell_NativePtyBridge_nativeClose(
    JNIEnv *env, jobject thiz, jint session_id) {
    (void)env; (void)thiz;
    pty_close_impl(session_id);
}

JNIEXPORT jint JNICALL
Java_com_example_shell_NativePtyBridge_nativeGetExitCode(
    JNIEnv *env, jobject thiz, jint session_id) {
    (void)env; (void)thiz;
    return pty_get_exit_code_impl(session_id);
}

// JNI bindings for com.akbar.terminal.NativePtyBridge (standalone AKBAR-TERMINAL project)
JNIEXPORT jint JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeCreateSession(
    JNIEnv *env, jobject thiz, jstring cmd, jobjectArray args, jstring cwd, jobjectArray envp, jint rows, jint cols) {
    (void)thiz;
    return pty_create_session_impl(env, cmd, args, cwd, envp, rows, cols);
}

JNIEXPORT jint JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeWrite(
    JNIEnv *env, jobject thiz, jint session_id, jbyteArray data, jint length) {
    (void)thiz;
    return pty_write_impl(env, session_id, data, length);
}

JNIEXPORT jint JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeRead(
    JNIEnv *env, jobject thiz, jint session_id, jbyteArray buffer, jint max_length) {
    (void)thiz;
    return pty_read_impl(env, session_id, buffer, max_length);
}

JNIEXPORT jint JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeResize(
    JNIEnv *env, jobject thiz, jint session_id, jint rows, jint cols) {
    (void)env; (void)thiz;
    return pty_resize_impl(session_id, rows, cols);
}

JNIEXPORT void JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeClose(
    JNIEnv *env, jobject thiz, jint session_id) {
    (void)env; (void)thiz;
    pty_close_impl(session_id);
}

JNIEXPORT jint JNICALL
Java_com_akbar_terminal_NativePtyBridge_nativeGetExitCode(
    JNIEnv *env, jobject thiz, jint session_id) {
    (void)env; (void)thiz;
    return pty_get_exit_code_impl(session_id);
}
