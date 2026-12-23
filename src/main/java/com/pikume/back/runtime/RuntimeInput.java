package com.pikume.back.runtime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class RuntimeInput {
    private static final Path DIRECTORY = Path.of("/app/runtime");
    private static final Path SOCKET = DIRECTORY.resolve("input.sock");
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(10);
    private static final int WAIT_SECONDS = 600;

    private RuntimeInput() {}

    public static void start(String[] args) {
        try {
            if (args.length >= 2 && args[0].equals("--runtime-input")) {
                System.exit(command(args[1]));
            }
            if (args.length == 1 && args[0].equals("--runtime-start")) {
                RuntimeSettings settings = receive();
                RuntimeApplication.run(settings);
                return;
            }
            System.exit(1);
        } catch (Exception ignored) {
            System.exit(1);
        }
    }

    private static int command(String command) throws Exception {
        if (command.equals("check")) {
            byte[] input = stdin();
            try {
                RuntimeSettings settings = RuntimeSettings.parse(input);
                RuntimeApplication.checkDatabase(settings);
                return 0;
            } finally {
                Arrays.fill(input, (byte) 0);
            }
        }
        if (!command.equals("status") && !command.equals("send")) return 1;
        byte[] input = command.equals("send") ? stdin() : new byte[0];
        try {
            if (command.equals("send")) RuntimeSettings.parse(input);
            try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                try {
                    channel.connect(UnixDomainSocketAddress.of(SOCKET));
                } catch (IOException unavailable) {
                    if (command.equals("status")) {
                        System.out.print("NOT_READY");
                        return 0;
                    }
                    throw unavailable;
                }
                channel.configureBlocking(false);
                write(channel, ByteBuffer.wrap(new byte[]{(byte) (command.equals("status") ? 0 : 1)}));
                if (input.length > 0) write(channel, ByteBuffer.wrap(input));
                channel.shutdownOutput();
                byte[] response = read(channel, 128);
                if (command.equals("status")) {
                    String status = new String(response, StandardCharsets.US_ASCII);
                    if (!status.matches("WAITING|NOT_READY|[a-f0-9]{64}")) return 1;
                    System.out.print(status);
                    return 0;
                }
                return Arrays.equals(response, new byte[]{1}) ? 0 : 1;
            }
        } finally {
            Arrays.fill(input, (byte) 0);
        }
    }

    private static byte[] stdin() throws Exception {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        Thread reader = new Thread(() -> {
            try {
                result.complete(System.in.readNBytes(RuntimeSettings.MAX_BYTES + 1));
            } catch (IOException e) {
                result.completeExceptionally(e);
            }
        });
        reader.setDaemon(true);
        reader.start();
        byte[] bytes = result.get(IO_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        if (bytes.length > RuntimeSettings.MAX_BYTES) throw new IllegalArgumentException();
        return bytes;
    }

    private static RuntimeSettings receive() throws Exception {
        if (!Files.exists(DIRECTORY)) {
            Files.createDirectory(DIRECTORY, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
        }
        if (Files.isSymbolicLink(DIRECTORY) || !Files.isDirectory(DIRECTORY)
                || !Files.getPosixFilePermissions(DIRECTORY).equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException();
        Files.deleteIfExists(SOCKET);
        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            server.bind(UnixDomainSocketAddress.of(SOCKET));
            Files.setPosixFilePermissions(SOCKET, PosixFilePermissions.fromString("rw-------"));
            server.configureBlocking(false);
        } catch (Exception e) {
            server.close();
            Files.deleteIfExists(SOCKET);
            throw e;
        }
        CompletableFuture<RuntimeSettings> received = new CompletableFuture<>();
        Thread listener = new Thread(() -> serve(server, received), "runtime-input");
        listener.setDaemon(true);
        listener.start();
        try {
            return received.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            server.close();
            Files.deleteIfExists(SOCKET);
            throw e;
        }
    }

    private static void serve(ServerSocketChannel server, CompletableFuture<RuntimeSettings> received) {
        String revision = null;
        try (server; Selector selector = Selector.open()) {
            server.register(selector, SelectionKey.OP_ACCEPT);
            while (server.isOpen()) {
                selector.select();
                selector.selectedKeys().clear();
                SocketChannel accepted = server.accept();
                if (accepted == null) continue;
                try (SocketChannel channel = accepted) {
                    channel.configureBlocking(false);
                    byte[] request = read(channel, RuntimeSettings.MAX_BYTES + 1);
                    try {
                        if (request.length == 1 && request[0] == 0) {
                            String status = revision != null ? revision : received.isDone() ? "NOT_READY" : "WAITING";
                            write(channel, ByteBuffer.wrap(status.getBytes(StandardCharsets.US_ASCII)));
                        } else if (request.length > 1 && request[0] == 1 && !received.isDone()) {
                            byte[] input = Arrays.copyOfRange(request, 1, request.length);
                            try {
                                RuntimeSettings settings = RuntimeSettings.parse(input);
                                revision = settings.get("RUNTIME_REVISION");
                                received.complete(settings);
                                write(channel, ByteBuffer.wrap(new byte[]{1}));
                            } catch (Exception invalid) {
                                write(channel, ByteBuffer.wrap(new byte[]{0}));
                            } finally {
                                Arrays.fill(input, (byte) 0);
                            }
                        } else {
                            write(channel, ByteBuffer.wrap(new byte[]{0}));
                        }
                    } finally {
                        Arrays.fill(request, (byte) 0);
                    }
                } catch (Exception ignored) {
                    // A disconnected client cannot affect an already accepted input.
                }
            }
        } catch (Exception ignored) {
            received.completeExceptionally(new IllegalStateException());
        } finally {
            try { Files.deleteIfExists(SOCKET); } catch (IOException ignored) {}
        }
    }

    private static byte[] read(SocketChannel channel, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteBuffer buffer = ByteBuffer.allocate(4096);
        long deadline = System.nanoTime() + IO_TIMEOUT.toNanos();
        try (Selector selector = Selector.open()) {
            channel.register(selector, SelectionKey.OP_READ);
            while (true) {
                int count = channel.read(buffer);
                if (count < 0) return output.toByteArray();
                if (count == 0) {
                    await(selector, deadline);
                    continue;
                }
                if (output.size() + count > limit) throw new IOException();
                output.write(buffer.array(), 0, count);
                buffer.clear();
            }
        }
    }

    private static void write(SocketChannel channel, ByteBuffer buffer) throws IOException {
        long deadline = System.nanoTime() + IO_TIMEOUT.toNanos();
        try (Selector selector = Selector.open()) {
            channel.register(selector, SelectionKey.OP_WRITE);
            while (buffer.hasRemaining()) {
                if (channel.write(buffer) == 0) await(selector, deadline);
            }
        }
    }

    private static void await(Selector selector, long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || selector.select(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining))) == 0)
            throw new IOException();
        selector.selectedKeys().clear();
    }
}
