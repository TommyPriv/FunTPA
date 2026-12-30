package de.funsmp.funtpa;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class FunTPA extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private final MiniMessage mini = MiniMessage.miniMessage();
    private final Map<UUID, Request> requests = new LinkedHashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, BukkitTask> teleports = new HashMap<>();
    private final Map<UUID, Location> teleportOrigins = new HashMap<>();
    private final Set<UUID> teleporting = new HashSet<>();
    private final Map<UUID, Long> teleportDamage = new HashMap<>();
    private int expiryTask;

    private record Request(UUID id, UUID sender, UUID target, boolean here, long expiresAt) {}

    @Override public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        if (!new java.io.File(getDataFolder(), "messages.yml").exists()) saveResource("messages.yml", false);
        for (String name : List.of("tpa","tpahere","tpaccept","tpadeny","tpadelete","funtpa")) {
            PluginCommand command = getCommand(name);
            if (command != null) { command.setExecutor(this); command.setTabCompleter(this); }
        }
        getServer().getPluginManager().registerEvents(this, this);
        expiryTask = getServer().getScheduler().scheduleSyncRepeatingTask(this, this::expireRequests, 20L, 20L);
        getLogger().info("FunTPA enabled.");
    }

    @Override public void onDisable() {
        if (expiryTask != 0) getServer().getScheduler().cancelTask(expiryTask);
        teleports.values().forEach(BukkitTask::cancel);
        teleports.clear(); teleportOrigins.clear(); teleporting.clear(); requests.clear(); cooldowns.clear();
    }

    private org.bukkit.configuration.file.YamlConfiguration messages() {
        return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File(getDataFolder(), "messages.yml"));
    }
    private Component msg(String key, Map<String,String> values) {
        String prefix = messages().getString("prefix", "<white>Fun</white><aqua>TPA</aqua> <dark_gray>»</dark_gray> <white>");
        String body = messages().getString("messages."+key, "<red>Missing message: "+key+"</red>");
        for (var e: values.entrySet()) body = body.replace("{"+e.getKey()+"}", e.getValue());
        return mini.deserialize(prefix + body);
    }
    private Component msg(String key) { return msg(key, Map.of()); }
    private void send(CommandSender s, String key) { s.sendMessage(msg(key)); }
    private void send(CommandSender s, String key, String k, String v) { s.sendMessage(msg(key, Map.of(k,v))); }
    private boolean enabled(CommandSender s) {
        if (!getConfig().getBoolean("settings.enabled", true)) { send(s,"disabled"); return false; }
        return true;
    }
    private Player player(CommandSender s) {
        if (s instanceof Player p) return p;
        send(s,"player-only"); return null;
    }
    private String safeName(UUID id) {
        Player p = Bukkit.getPlayer(id); return p == null ? "Offline" : p.getName();
    }
    private void sound(Player p, String path) {
        if (!getConfig().getBoolean("settings.sounds.enabled", true)) return;
        try { p.playSound(p.getLocation(), Sound.valueOf(getConfig().getString("settings.sounds."+path,"ENTITY_EXPERIENCE_ORB_PICKUP")), 1f, 1f); }
        catch (IllegalArgumentException ignored) { getLogger().warning("Unknown sound in config: "+path); }
    }
    private long timeout() { return Math.max(1,getConfig().getLong("settings.request-timeout-seconds",60)); }

    private boolean createRequest(Player sender, Player target, boolean here) {
        if (sender.equals(target)) { send(sender,"self"); return false; }
        long now=System.currentTimeMillis();
        if (!sender.hasPermission("funtpa.bypass.cooldown")) {
            long until=cooldowns.getOrDefault(sender.getUniqueId(),0L);
            if (until>now) { send(sender,"cooldown","seconds",String.valueOf(Math.max(1,(until-now+999)/1000))); return false; }
        }
        boolean bypass=sender.hasPermission("funtpa.bypass.limit");
        long outgoing=requests.values().stream().filter(r->r.sender.equals(sender.getUniqueId())).count();
        long incoming=requests.values().stream().filter(r->r.target.equals(target.getUniqueId())).count();
        if (!bypass && outgoing>=getConfig().getInt("settings.max-outgoing-requests",5)) { send(sender,"outgoing-limit"); return false; }
        if (!bypass && incoming>=getConfig().getInt("settings.max-incoming-requests",10)) { send(sender,"incoming-limit"); return false; }
        // Replace an earlier request in the same direction; preserve a single unambiguous pair.
        requests.values().removeIf(r -> r.sender.equals(sender.getUniqueId()) && r.target.equals(target.getUniqueId()));
        Request r=new Request(UUID.randomUUID(),sender.getUniqueId(),target.getUniqueId(),here,now+timeout()*1000L);
        requests.put(r.id,r);
        cooldowns.put(sender.getUniqueId(),now+Math.max(0,getConfig().getLong("settings.request-cooldown-seconds",5))*1000L);
        send(sender,"sent","player",target.getName());
        Player recipient=target;
        String key=here?"incoming-here":"incoming-tpa";
        recipient.sendMessage(msg(key,Map.of("player",sender.getName())));
        if (getConfig().getBoolean("settings.chat-buttons.enabled",true)) {
            recipient.sendMessage(button("accept","/tpaccept "+sender.getName(),"Anfrage annehmen")
                    .append(Component.space()).append(button("deny","/tpadeny "+sender.getName(),"Anfrage ablehnen"))
                    .append(Component.space()).append(button("details","/funtpa details "+r.id,"Anfragedetails")));
            sender.sendMessage(button("delete","/tpadelete "+target.getName(),"Anfrage zurückziehen"));
        }
        sound(target,"request");
        return true;
    }

    private Component button(String configKey,String command,String hover) {
        String fallback=switch(configKey){case "accept"->"<green>[✔ Annehmen]</green>";case "deny"->"<red>[✖ Ablehnen]</red>";case "delete"->"<red>[✖ Anfrage zurückziehen]</red>";default->"<gray>[ℹ Details]</gray>";};
        String text=getConfig().getString("settings.chat-buttons."+configKey,fallback);
        return mini.deserialize(text).clickEvent(ClickEvent.runCommand(command)).hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    private Request findIncoming(Player target,String name) {
        return requests.values().stream().filter(r->r.target.equals(target.getUniqueId()))
                .filter(r->name==null || safeName(r.sender).equalsIgnoreCase(name))
                .max(Comparator.comparingLong(r->r.expiresAt-timeout()*1000L)).orElse(null);
    }
    private void accept(Player target,String name) {
        Request r=findIncoming(target,name);
        if(r==null || r.expiresAt<=System.currentTimeMillis()){send(target,"no-request");return;}
        Player sender=Bukkit.getPlayer(r.sender);
        if(sender==null){requests.remove(r.id);send(target,"not-found");return;}
        if(!getConfig().getBoolean("settings.teleport.allow-cross-world",true) && !sender.getWorld().equals(target.getWorld())){send(target,"cross-world");return;}
        requests.remove(r.id);
        send(target,"accepted","player",sender.getName()); send(sender,"accepted-sender","player",target.getName());
        sound(target,"accept"); sound(sender,"accept");
        Player mover=r.here?target:sender;
        Player destination=r.here?sender:target;
        beginTeleport(mover,destination);
    }
    private void deny(Player target,String name) {
        Request r=findIncoming(target,name);
        if(r==null){send(target,"no-request");return;}
        requests.remove(r.id); send(target,"denied","player",safeName(r.sender));
        Player sender=Bukkit.getPlayer(r.sender);
        if(sender!=null){send(sender,"denied-sender","player",target.getName());sound(sender,"deny");}
        sound(target,"deny");
    }
    private void delete(Player sender,String name) {
        List<Request> found=requests.values().stream().filter(r->r.sender.equals(sender.getUniqueId()))
                .filter(r->name==null || safeName(r.target).equalsIgnoreCase(name)).toList();
        found.forEach(r->{requests.remove(r.id); Player target=Bukkit.getPlayer(r.target);if(target!=null)send(target,"deleted-target","player",sender.getName());});
        send(sender,"deleted","count",String.valueOf(found.size()));
    }
    private void beginTeleport(Player mover,Player destination) {
        cancelTeleport(mover.getUniqueId(),false);
        int delay=Math.max(0,getConfig().getInt("settings.teleport.delay-seconds",0));
        if(delay==0){doTeleport(mover,destination);return;}
        teleporting.add(mover.getUniqueId()); teleportOrigins.put(mover.getUniqueId(),mover.getLocation().clone());
        send(mover,"teleporting","seconds",String.valueOf(delay));
        teleports.put(mover.getUniqueId(),getServer().getScheduler().runTaskLater(this,()->{
            teleports.remove(mover.getUniqueId()); teleportOrigins.remove(mover.getUniqueId()); teleporting.remove(mover.getUniqueId());
            if(!mover.isOnline()||!destination.isOnline()||mover.isDead()||destination.isDead()) { if(mover.isOnline())send(mover,"teleport-cancelled");return; }
            if(!getConfig().getBoolean("settings.teleport.allow-cross-world",true)&&!mover.getWorld().equals(destination.getWorld())){send(mover,"cross-world");return;}
            doTeleport(mover,destination);
        },delay*20L));
    }
    private void doTeleport(Player mover,Player destination) {
        if(!mover.isOnline()||!destination.isOnline())return;
        Location safe=findSafe(destination.getLocation());
        mover.teleportAsync(safe).thenAccept(ok -> getServer().getScheduler().runTask(this,()->{if(ok&&mover.isOnline())send(mover,"teleported");}));
    }
    private Location findSafe(Location base) {
        Location loc=base.clone();
        for(int y=0;y<=3;y++){Location test=base.clone().add(0,y,0);if(test.getBlock().isPassable()&&test.clone().add(0,1,0).getBlock().isPassable()&&test.clone().subtract(0,1,0).getBlock().getType().isSolid())return test;}
        return loc.add(0,1,0);
    }
    private void cancelTeleport(UUID id,boolean notify) {
        BukkitTask task=teleports.remove(id); if(task!=null)task.cancel();
        teleportOrigins.remove(id); teleporting.remove(id);
        Player p=Bukkit.getPlayer(id); if(notify&&p!=null)send(p,"teleport-cancelled");
    }
    private void expireRequests() {
        long now=System.currentTimeMillis();
        for(Request r:new ArrayList<>(requests.values()))if(r.expiresAt<=now){
            requests.remove(r.id); Player a=Bukkit.getPlayer(r.sender),b=Bukkit.getPlayer(r.target);
            if(a!=null)send(a,"expired","player",safeName(r.target));
            if(b!=null)send(b,"expired-target","player",safeName(r.sender));
        }
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        String cmd=command.getName().toLowerCase(Locale.ROOT);
        if(cmd.equals("funtpa")) {
            if(args.length==2 && args[0].equalsIgnoreCase("details") && sender instanceof Player viewer && sender.hasPermission("funtpa.use")) {
                try {
                    Request r=requests.get(UUID.fromString(args[1]));
                    if(r!=null && r.target.equals(viewer.getUniqueId())) viewer.sendMessage(msg("details",Map.of("player",safeName(r.sender),"type",r.here?"TPA-HERE":"TPA","seconds",String.valueOf(Math.max(0,(r.expiresAt-System.currentTimeMillis())/1000)))));
                } catch(IllegalArgumentException ignored) {}
                return true;
            }
            if(!sender.hasPermission("funtpa.admin"))return true;
            if(args.length==1&&args[0].equalsIgnoreCase("reload")){reloadConfig();send(sender,"reloaded");return true;}
            if(args.length==1&&args[0].equalsIgnoreCase("status")){sender.sendMessage(msg("status",Map.of("enabled",String.valueOf(getConfig().getBoolean("settings.enabled")),"requests",String.valueOf(requests.size()),"teleports",String.valueOf(teleports.size()))));return true;}
            if(args.length==2&&args[0].equalsIgnoreCase("details")) {
                try {UUID id=UUID.fromString(args[1]);Request r=requests.get(id);if(r!=null&&sender instanceof Player p&&r.target.equals(p.getUniqueId()))p.sendMessage(msg("details",Map.of("player",safeName(r.sender),"type",r.here?"TPA-HERE":"TPA","seconds",String.valueOf(Math.max(0,(r.expiresAt-System.currentTimeMillis())/1000)))));}
                catch(IllegalArgumentException ignored){} return true;
            }
            sender.sendMessage(Component.text("Usage: /funtpa <reload|status>"));return true;
        }
        if(!sender.hasPermission("funtpa.use"))return true;
        if(!enabled(sender))return true;
        if(cmd.equals("tpa")||cmd.equals("tpahere")) {
            if(args.length!=1){send(sender,cmd.equals("tpa")?"usage-tpa":"usage-tpahere");return true;}
            Player p=player(sender),target=Bukkit.getPlayerExact(args[0]);if(p==null)return true;
            if(target==null){send(sender,"not-found");return true;}createRequest(p,target,cmd.equals("tpahere"));return true;
        }
        Player p=player(sender);if(p==null)return true;
        String name=args.length==0?null:args[0];
        switch(cmd){case "tpaccept"->accept(p,name);case "tpadeny"->deny(p,name);case "tpadelete"->delete(p,name);}
        return true;
    }
    @Override public List<String> onTabComplete(CommandSender sender,Command command,String alias,String[] args) {
        String c=command.getName().toLowerCase(Locale.ROOT);
        if(c.equals("funtpa")&&args.length==1)return List.of("reload","status").stream().filter(s->s.startsWith(args[0].toLowerCase())).toList();
        if(args.length==1&&(c.equals("tpa")||c.equals("tpahere")))return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(n->n.toLowerCase().startsWith(args[0].toLowerCase())).toList();
        if(args.length==1&&(c.equals("tpaccept")||c.equals("tpadeny")||c.equals("tpadelete"))&&sender instanceof Player p)
            return requests.values().stream().filter(r->c.equals("tpadelete")?r.sender.equals(p.getUniqueId()):r.target.equals(p.getUniqueId()))
                    .map(r->safeName(c.equals("tpadelete")?r.target:r.sender)).distinct().toList();
        return List.of();
    }
    @EventHandler public void onQuit(PlayerQuitEvent e) {
        UUID id=e.getPlayer().getUniqueId();
        requests.values().removeIf(r->r.sender.equals(id)||r.target.equals(id));
        cooldowns.remove(id); cancelTeleport(id,false);
    }
    @EventHandler public void onMove(PlayerMoveEvent e) {
        UUID id=e.getPlayer().getUniqueId();if(!teleporting.contains(id)||e.getTo()==null)return;
        Location from=e.getFrom(),to=e.getTo();
        if(from.getWorld()!=to.getWorld()||from.distanceSquared(to)>0.0001)cancelTeleport(id,true);
    }
    @EventHandler public void onDeath(PlayerDeathEvent e) { if(teleporting.contains(e.getEntity().getUniqueId()))cancelTeleport(e.getEntity().getUniqueId(),true); }
    @EventHandler public void onDamage(EntityDamageEvent e) {
        if(e.getEntity() instanceof Player p&&getConfig().getBoolean("settings.teleport.cancel-on-damage",false)&&teleporting.contains(p.getUniqueId()))cancelTeleport(p.getUniqueId(),true);
    }
}
