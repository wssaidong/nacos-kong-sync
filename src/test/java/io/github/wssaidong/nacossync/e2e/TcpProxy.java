package io.github.wssaidong.nacossync.e2e;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 测试内 TCP 代理:通过 pause/resume 模拟 Nacos/Kong 网络不可达,验证失败不动 Kong 与恢复追平。
 */
final class TcpProxy implements AutoCloseable {

    private final String targetHost;
    private final int targetPort;
    private final int listenPort;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket serverSocket;
    private volatile boolean accepting;
    private Thread acceptThread;

    TcpProxy(String targetHost, int targetPort) throws IOException {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.listenPort = serverSocket.getLocalPort();
        this.accepting = true;
        startAcceptLoop();
    }

    int port() {
        return listenPort;
    }

    String url() {
        return "http://127.0.0.1:" + listenPort;
    }

    synchronized void pause() {
        accepting = false;
        closeServerSocket();
        closeActiveSockets();
    }

    synchronized void resume() throws IOException {
        if (accepting) {
            return;
        }
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), listenPort));
        serverSocket = socket;
        accepting = true;
        startAcceptLoop();
    }

    private void startAcceptLoop() {
        acceptThread = new Thread(this::acceptLoop, "e2e-tcp-proxy-" + listenPort);
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void acceptLoop() {
        while (accepting) {
            try {
                Socket client = serverSocket.accept();
                sockets.add(client);
                Socket upstream = new Socket(targetHost, targetPort);
                sockets.add(upstream);
                pipe(client, upstream);
                pipe(upstream, client);
            } catch (IOException e) {
                if (accepting) {
                    // 连接被 pause 中断属于预期行为
                    continue;
                }
                return;
            }
        }
    }

    private void pipe(Socket from, Socket to) {
        Thread thread = new Thread(() -> copy(from, to), "e2e-proxy-pipe-" + listenPort);
        thread.setDaemon(true);
        thread.start();
    }

    private void copy(Socket from, Socket to) {
        try (InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException ignored) {
            // 任一侧关闭就结束这条连接
        } finally {
            closeQuietly(from);
            closeQuietly(to);
            sockets.remove(from);
            sockets.remove(to);
        }
    }

    private void closeServerSocket() {
        ServerSocket socket = serverSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    private void closeActiveSockets() {
        for (Socket socket : sockets) {
            closeQuietly(socket);
            sockets.remove(socket);
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (SocketException ignored) {
            // ignore
        } catch (IOException ignored) {
            // ignore
        }
    }

    @Override
    public void close() {
        pause();
        Thread thread = acceptThread;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
