import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import javax.swing.*;
import java.awt.BorderLayout;

public final class Setup {
    record Entry(String path, String hash, String url) {}
    static final String TITLE = "Iron Horizon  •  Minecraft 1.21.1";
    static final int TIMEOUT = 120000;
    static InputStream resource(String name) throws IOException {
        var stream = Setup.class.getResourceAsStream("/"+name);
        if (stream == null) throw new IOException("Missing resource: "+name);
        return stream;
    }
    static String digest(Path path) throws Exception {
        var md = MessageDigest.getInstance("SHA-512");
        try (var in = new DigestInputStream(Files.newInputStream(path),md)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(md.digest());
    }
    static List<Entry> entries() throws IOException {
        var list = new ArrayList<Entry>();
        try (var reader = new BufferedReader(new InputStreamReader(resource("files.tsv"), java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line; (line=reader.readLine())!=null;) {
                var a=line.split("\t",-1);
                list.add(new Entry(a[0], a[1], a[2]));
            }
        }
        return list;
    }
    static void fetch(Entry e, Path f) throws Exception {
        Path tmp=Files.createTempFile(f.getParent(),".ih-",".part");
        try {
            for (int attempt=0;;attempt++) {
                try {
                    var c=URI.create(e.url()).toURL().openConnection();
                    c.setRequestProperty("User-Agent","IronHorizon-Installer/1.0 (+https://github.com/deathcorporated/iron-horizon)");
                    c.setConnectTimeout(25000);
                    c.setReadTimeout(TIMEOUT);
                    try (var in=c.getInputStream()) { Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING); }
                    if (!digest(tmp).equals(e.hash())) throw new IOException("SHA-512 не совпадает");
                    break;
                } catch(IOException ex) {
                    if(attempt==2) throw ex;
                    Thread.sleep(1500L*(attempt+1));
                }
            }
            Files.move(tmp,f);
        } finally { Files.deleteIfExists(tmp); }
    }
    static Path profileDirectory(Path selected) throws IOException {
        if(selected.toString().isBlank())
            throw new IOException("Укажите путь к игровому профилю.");
        Files.createDirectories(selected);
        Path root=selected.toRealPath();
        Path parent=root.getParent();
        Path home=Path.of(System.getProperty("user.home"));
        var shared=new ArrayList<>(List.of(home, home.resolve(".minecraft"),
                home.resolve("Library/Application Support/minecraft")));
        String appData=System.getenv("APPDATA");
        if(appData!=null && !appData.isBlank()) shared.add(Path.of(appData,".minecraft"));
        String message="Выберите отдельный игровой профиль. Общую папку игры, mods и config использовать нельзя.";
        for(Path path:shared)
            if(Files.exists(path) && Files.isSameFile(root,path)) throw new IOException(message);
        if(parent==null || root.endsWith("mods") || root.endsWith("config"))
            throw new IOException(message);
        if(root.endsWith(".minecraft") && !Files.isRegularFile(parent.resolve("instance.cfg"))
                && (parent.getParent()==null || !parent.getParent().endsWith("instances")))
            throw new IOException(message);
        if(Files.isRegularFile(root.resolve("instance.cfg"))) {
            for(String name:List.of(".minecraft","minecraft")) {
                Path game=root.resolve(name);
                if(Files.isDirectory(game))
                    throw new IOException("Выбрана папка экземпляра лаунчера. Выберите игровую папку: "+game);
            }
        }
        return root;
    }
    static void install(Path selected, Consumer<String> log) throws Exception {
        var files=entries();
        Path root=profileDirectory(selected);
        var todo=new ArrayList<Entry>();
        var accepted=new HashSet<Path>();
        var deferred=new ArrayList<Entry>();
        for (Entry e:files) {
            var f=root.resolve(e.path()).normalize();
            if(!f.startsWith(root)) throw new IOException(e.path());
            for(Path parent=f; !parent.equals(root); parent=parent.getParent()) {
                if (Files.isSymbolicLink(parent)) throw new IOException("Символическая ссылка: "+parent);
                if(!parent.equals(f) && Files.exists(parent) && !Files.isDirectory(parent))
                    throw new IOException("Вместо папки найден файл: "+parent+"\nВыберите чистый профиль.");
            }
            if(Files.exists(f)) {
                if(!Files.isRegularFile(f)) throw new IOException(f.toString());
                if(!digest(f).equals(e.hash())) {
                    if(e.path().equals("options.txt"))
                        {log.accept("Оставлены настройки "+e.path());continue;}
                    if(e.path().startsWith("config/"))
                        throw new IOException("Конфигурация отличается от сборки: "+f+
                            "\nФайл сохранён. Сделайте резервную копию и перенесите его из профиля перед повторной установкой или выберите чистый профиль.");
                    throw new IOException("Файл отличается: "+f+"\nВыберите чистый профиль.");
                }
                if(e.path().startsWith("mods/")) accepted.add(f.toRealPath());
            } else if(e.url().isEmpty()) deferred.add(e);
            else todo.add(e);
        }
        // Some launchers rename files. Recognize them by content before downloading.
        Path mods=root.resolve("mods");
        if(Files.isDirectory(mods)) try(var existing=Files.list(mods)) {
            for(var p:existing.toList()) {
                if(!p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Ожидался обычный файл JAR без ссылки: "+p);
                if(accepted.contains(p.toRealPath())) continue;
                String sha=digest(p);
                if(!todo.removeIf(e->e.path().startsWith("mods/")&&e.hash().equals(sha)))
                    throw new IOException("В папке mods посторонний JAR: "+p.getFileName()+"\nВыберите чистый профиль.");
            }
        }
        var errors=new ConcurrentLinkedQueue<String>();
        var pool=Executors.newFixedThreadPool(3);
        var done=new AtomicInteger();
        final Path folder=root;
        try {
            for(Entry e:todo) pool.execute(()->{
                try{
                    var f=folder.resolve(e.path());Files.createDirectories(f.getParent());
                    fetch(e,f);
                }catch(Exception ex){errors.add(e.path()+" — "+ex.getMessage());}
                log.accept(done.incrementAndGet()+" / "+todo.size()+"   "+e.path());
            });
        }finally{pool.shutdown();}
        while(!pool.awaitTermination(1,TimeUnit.SECONDS)) { }
        if(!errors.isEmpty()) throw new IOException("Запустите установщик повторно. Ошибок: "+errors.size()+"\n"+String.join("\n",errors.stream().limit(5).toList()));
        for(Entry e:deferred){
            var f=root.resolve(e.path());
            Files.createDirectories(f.getParent());
            Path tmp=Files.createTempFile(f.getParent(),".ih-",".part");
            try(var in=resource("profile/"+e.path())) {
                Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING);
                if(!digest(tmp).equals(e.hash())) throw new IOException(e.path());
                Files.move(tmp,f);
            }finally{ Files.deleteIfExists(tmp); }
        }
        log.accept("Профиль готов. Запустите Minecraft 1.21.1 с NeoForge 21.1.268. Карта завода — F8.");
    }
    static void gui() {
        var frame=new JFrame(TITLE);
        var content=new JPanel(new BorderLayout(12,12));
        content.setBorder(BorderFactory.createEmptyBorder(18,18,18,18));
        content.add(new JLabel("<html><h2>Iron Horizon &nbsp; / &nbsp; NeoForge 21.1.268</h2>Закройте игру. Выберите папку нового профиля или профиль из ZIP CurseForge.<br>127 файлов с Modrinth, CurseMaven и Maven разработчиков. Около 510 МБ.<br>Установщик проверяет SHA-512 и добавляет недостающие файлы.</html>"),BorderLayout.NORTH);
        var output=new JTextArea(9,54);output.setEditable(false);
        content.add(new JScrollPane(output));
        var button=new JButton("Выбрать профиль и установить");
        content.add(button,BorderLayout.SOUTH);
        button.addActionListener(event->{
            var picker=new JFileChooser(new File("."));
            picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if(picker.showOpenDialog(frame)!=JFileChooser.APPROVE_OPTION)return;
            Path path=picker.getSelectedFile().toPath();
            if(JOptionPane.showConfirmDialog(frame,"Установить сборку в эту папку?\n"+path,TITLE,JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            button.setEnabled(false);output.setText("Проверка файлов…\n");
            Consumer<String> log=s->SwingUtilities.invokeLater(()->{output.append(s+"\n");output.setCaretPosition(output.getDocument().getLength());});
            new Thread(()->{
                try{install(path,log);}catch(Exception ex){log.accept("Установка не завершена. "+ex);}
                finally{SwingUtilities.invokeLater(()->button.setEnabled(true));}
            }).start();
        });
        frame.setContentPane(content);frame.pack();frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);frame.setVisible(true);
    }
    public static void main(String[] args) throws Exception {
        if(args.length==0) SwingUtilities.invokeLater(Setup::gui);
        else if(args.length==2 && args[0].equals("--install")) install(Path.of(args[1]),System.out::println);
        else throw new IllegalArgumentException("java -jar Iron-Horizon-Setup.jar --install <profile>");
    }
}
