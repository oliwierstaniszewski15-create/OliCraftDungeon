package pl.olicraft.dungeons;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public final class OlicraftDungeons extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private final Map<UUID, Run> playerRuns = new HashMap<>();
    private final Map<UUID, Run> ownerRuns = new HashMap<>();
    private final Map<UUID, Invite> invites = new HashMap<>();
    private final Map<String, Location> portals = new HashMap<>();
    private final Set<Integer> occupiedSlots = new HashSet<>();
    private final Map<UUID, Set<String>> openedChests = new HashMap<>();
    private NamespacedKey chestKey;
    private NamespacedKey mobKey;
    private Random random = new Random();

    private record Invite(UUID owner, long expires, boolean invasion) {}
    private static final class Run {
        final UUID owner;
        final String tier;
        final int slot;
        final Location center;
        final Set<UUID> members = new HashSet<>();
        final Set<UUID> invaders = new HashSet<>();
        final Set<UUID> mobs = new HashSet<>();
        final Set<Location> chests = new HashSet<>();
        int wave;
        boolean boss;
        boolean finished;
        BukkitTask task;
        Run(Player owner, String tier, int slot, Location center) {
            this.owner = owner.getUniqueId(); this.tier = tier; this.slot = slot; this.center = center;
            members.add(owner.getUniqueId());
        }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        chestKey = new NamespacedKey(this, "dungeon_chest");
        mobKey = new NamespacedKey(this, "dungeon_mob");
        Objects.requireNonNull(getCommand("dungeon")).setExecutor(this);
        Objects.requireNonNull(getCommand("dungeon")).setTabCompleter(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("OlicraftDungeons 2.0.0 enabled.");
    }

    @Override public void onDisable() {
        for (Run r : new HashSet<>(ownerRuns.values())) cleanup(r, false);
    }

    private String c(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private ConfigurationSection tier(String t) { return getConfig().getConfigurationSection("tiers." + t.toUpperCase(Locale.ROOT)); }
    private boolean validTier(String t) { return tier(t) != null; }
    private void msg(CommandSender s, String m) { s.sendMessage(c("&8[&6Dungeons&8] &r" + m)); }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (a.length == 0) { help(sender); return true; }
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            if (!sender.hasPermission("olicraftdungeons.admin")) { msg(sender, "&cBrak uprawnień."); return true; }
            reloadConfig(); msg(sender, "&aKonfiguracja przeładowana."); return true;
        }
        if (!(sender instanceof Player p)) { msg(sender, "&cTej komendy używa gracz."); return true; }
        switch (sub) {
            case "enter" -> {
                if (a.length < 2 || !validTier(a[1])) { msg(p, "&c/dungeon enter <F|E|B|A|S|S+>"); return true; }
                begin(p, a[1].toUpperCase(Locale.ROOT), false);
            }
            case "invite" -> {
                if (a.length < 2) { msg(p, "&c/dungeon invite <gracz>"); return true; }
                Run r = ownerRuns.get(p.getUniqueId());
                Player target = Bukkit.getPlayerExact(a[1]);
                if (r == null || target == null || target.equals(p)) { msg(p, "&cMusisz mieć aktywny loch, a gracz musi być online."); return true; }
                invites.put(target.getUniqueId(), new Invite(p.getUniqueId(), System.currentTimeMillis() + getConfig().getLong("settings.invitation-seconds", 60)*1000, false));
                msg(target, "&eZaproszenie od &6" + p.getName() + "&e. /dungeon join " + p.getName());
                msg(p, "&aZaproszenie wysłane.");
            }
            case "join" -> {
                if (a.length < 2) { msg(p, "&c/dungeon join <właściciel>"); return true; }
                Player owner = Bukkit.getPlayerExact(a[1]);
                Invite in = invites.get(p.getUniqueId());
                if (owner == null || in == null || !in.owner().equals(owner.getUniqueId()) || in.expires() < System.currentTimeMillis()) { msg(p, "&cBrak ważnego zaproszenia."); return true; }
                joinRun(p, owner, false);
                invites.remove(p.getUniqueId());
            }
            case "invade" -> {
                if (a.length < 2) { msg(p, "&c/dungeon invade <właściciel>"); return true; }
                Player owner = Bukkit.getPlayerExact(a[1]);
                if (owner == null) { msg(p, "&cWłaściciel musi być online."); return true; }
                joinRun(p, owner, true);
            }
            case "accept" -> {
                Invite in = invites.get(p.getUniqueId());
                if (in == null || in.expires() < System.currentTimeMillis()) { msg(p, "&cNie masz ważnego zaproszenia."); return true; }
                Player owner = Bukkit.getPlayer(in.owner());
                if (owner == null) { msg(p, "&cWłaściciel jest offline."); return true; }
                joinRun(p, owner, false); invites.remove(p.getUniqueId());
            }
            case "leave" -> {
                Run r = playerRuns.get(p.getUniqueId());
                if (r == null) { msg(p, "&cNie jesteś w lochu."); return true; }
                if (r.owner.equals(p.getUniqueId())) cleanup(r, true);
                else { r.members.remove(p.getUniqueId()); r.invaders.remove(p.getUniqueId()); playerRuns.remove(p.getUniqueId()); teleportOut(p); msg(p, "&eOpuściłeś loch."); }
            }
            case "setportal" -> {
                if (!p.hasPermission("olicraftdungeons.admin")) { msg(p, "&cBrak uprawnień."); return true; }
                if (a.length < 2 || !validTier(a[1])) { msg(p, "&c/dungeon setportal <tier>"); return true; }
                Block b = p.getTargetBlockExact(6);
                if (b == null) { msg(p, "&cPatrz na blok, który ma być portalem."); return true; }
                String t = a[1].toUpperCase(Locale.ROOT);
                getConfig().set("portals." + t + ".world", b.getWorld().getName());
                getConfig().set("portals." + t + ".x", b.getX());
                getConfig().set("portals." + t + ".y", b.getY());
                getConfig().set("portals." + t + ".z", b.getZ());
                saveConfig(); portals.put(t, b.getLocation()); msg(p, "&aPortal " + t + " ustawiony.");
            }
            case "end" -> {
                if (!p.hasPermission("olicraftdungeons.admin")) { msg(p, "&cBrak uprawnień."); return true; }
                Run r = ownerRuns.get(p.getUniqueId());
                if (r == null) msg(p, "&cNie masz aktywnego lochu."); else cleanup(r, true);
            }
            case "list" -> {
                msg(p, "&ePoziomy: &fF, E, B, A, S, S+");
                msg(p, "&eKoszty i nagrody: &fplugins/OlicraftDungeons/config.yml");
            }
            default -> help(p);
        }
        return true;
    }

    private void help(CommandSender s) {
        msg(s, "&e/dungeon enter <tier> &7- rozpocznij własny loch");
        msg(s, "&e/dungeon invite <gracz> &7- zaproś do swojej instancji");
        msg(s, "&e/dungeon join <właściciel> &7- dołącz po zaproszeniu");
        msg(s, "&e/dungeon invade <właściciel> &7- najedź cudzy loch (PvP)");
        msg(s, "&e/dungeon accept &7- zaakceptuj zaproszenie");
        msg(s, "&e/dungeon leave &7- opuść loch");
        msg(s, "&e/dungeon setportal <tier> &7- ustaw portal (admin)");
    }

    private void begin(Player p, String t, boolean fromPortal) {
        if (playerRuns.containsKey(p.getUniqueId())) { msg(p, "&cJuż jesteś w lochu."); return; }
        int slot = allocateSlot();
        if (slot < 0) { msg(p, "&cWszystkie instancje są zajęte. Spróbuj później."); return; }
        if (!charge(p, t, 100)) { occupiedSlots.remove(slot); return; }
        World w = Bukkit.getWorld(getConfig().getString("settings.instance-world", "world"));
        if (w == null) { occupiedSlots.remove(slot); msg(p, "&cNie znaleziono świata instancji."); return; }
        int spacing = getConfig().getInt("settings.instance-spacing", 80);
        int cols = 4;
        int x = getConfig().getInt("settings.instance-origin-x", 1000) + (slot % cols) * spacing;
        int z = getConfig().getInt("settings.instance-origin-z", 1000) + (slot / cols) * spacing;
        Location center = new Location(w, x, getConfig().getInt("settings.instance-origin-y", 80), z);
        Run r = new Run(p, t, slot, center);
        ownerRuns.put(p.getUniqueId(), r); playerRuns.put(p.getUniqueId(), r);
        buildArena(r);
        p.teleport(center.clone().add(0.5, 1, 0.5));
        msg(p, "&aRozpocząłeś loch &6" + t + "&a. Pokonaj fale i bossa!");
        spawnNextWave(r);
    }

    private int allocateSlot() {
        int max = getConfig().getInt("settings.max-instances", 24);
        for (int i=0;i<max;i++) if (occupiedSlots.add(i)) return i;
        return -1;
    }

    private void buildArena(Run r) {
        World w = r.center.getWorld();
        int cx = r.center.getBlockX(), cy = r.center.getBlockY(), cz = r.center.getBlockZ();
        // 31x31 arena, solid floor, 5-block-high boundary walls and dark roof.
        for (int x=-15;x<=15;x++) for (int z=-15;z<=15;z++) {
            w.getBlockAt(cx+x,cy-1,cz+z).setType(Material.DEEPSLATE_BRICKS,false);
            for (int y=0;y<=5;y++) {
                boolean edge = Math.abs(x)==15 || Math.abs(z)==15;
                if (edge || y==5) w.getBlockAt(cx+x,cy+y,cz+z).setType(edge ? Material.POLISHED_BLACKSTONE_BRICKS : Material.DEEPSLATE_TILES,false);
                else w.getBlockAt(cx+x,cy+y,cz+z).setType(Material.AIR,false);
            }
        }
        w.getBlockAt(cx,cy,cz).setType(Material.GOLD_BLOCK,false);
        // Chest positions; locked by PDC and filled after boss death.
        int n = tier(r.tier).getInt("chest-count",3);
        for (int i=0;i<n;i++) {
            int dx = (i%3-1)*7, dz = (i/3)*7-3;
            Location loc = new Location(w,cx+dx,cy,cz+dz);
            loc.getBlock().setType(Material.CHEST,false);
            if (loc.getBlock().getState() instanceof Chest chest) {
                chest.getPersistentDataContainer().set(chestKey, PersistentDataType.STRING, r.owner.toString()+":"+r.slot+":"+i);
                chest.update();
            }
            r.chests.add(loc);
        }
    }

    private boolean charge(Player p, String t, int multiplierPercent) {
        ConfigurationSection cost = tier(t).getConfigurationSection("cost");
        if (cost == null) return true;
        Map<Material,Integer> need = new LinkedHashMap<>();
        for (String key : cost.getKeys(false)) {
            Material m = Material.matchMaterial(key);
            if (m == null) continue;
            need.put(m, (int)Math.ceil(cost.getInt(key)*multiplierPercent/100.0));
        }
        for (var e:need.entrySet()) if (count(p,e.getKey()) < e.getValue()) {
            msg(p, "&cBrakuje &f"+e.getValue()+"x "+e.getKey().name()+"&c."); return false;
        }
        need.forEach((m,n)->remove(p,m,n));
        return true;
    }
    private int count(Player p, Material m) {
        int n=0; for(ItemStack it:p.getInventory().getStorageContents()) if(it!=null&&it.getType()==m)n+=it.getAmount(); return n;
    }
    private void remove(Player p, Material m, int n) {
        for(int i=0;i<36&&n>0;i++){ ItemStack it=p.getInventory().getItem(i); if(it==null||it.getType()!=m)continue;
            int take=Math.min(n,it.getAmount()); it.setAmount(it.getAmount()-take); n-=take; if(it.getAmount()==0)p.getInventory().setItem(i,null); }
    }

    private void joinRun(Player p, Player owner, boolean invasion) {
        Run r=ownerRuns.get(owner.getUniqueId());
        if(r==null||r.finished){msg(p,"&cTen gracz nie ma aktywnego lochu.");return;}
        if(playerRuns.containsKey(p.getUniqueId())){msg(p,"&cJuż jesteś w lochu.");return;}
        int percent=invasion?100+getConfig().getInt("settings.invasion-extra-percent",50):100;
        if(!charge(p,r.tier,percent))return;
        r.members.add(p.getUniqueId()); if(invasion)r.invaders.add(p.getUniqueId());
        playerRuns.put(p.getUniqueId(),r);
        p.teleport(r.center.clone().add(0.5,1,0.5));
        msg(p,invasion?"&cINWAZJA! PvP jest aktywne.":"&aDołączyłeś do lochu.");
        msg(owner,"&e"+p.getName()+(invasion?" &crozpoczął inwazję!":" &adołączył do lochu."));
        if(invasion) for(UUID id:r.members){Player member=Bukkit.getPlayer(id);if(member!=null)msg(member,"&cUwaga! Inwazja w lochu!");}
    }

    private void spawnNextWave(Run r) {
        if(r.finished)return;
        ConfigurationSection sec=tier(r.tier);
        r.wave++;
        int max=sec.getInt("waves",2);
        if(r.wave>max){spawnBoss(r);return;}
        EntityType type=entityType(sec.getString("mob"),EntityType.ZOMBIE);
        int count=sec.getInt("mobs-per-wave",4);
        for(int i=0;i<count;i++){
            double angle=2*Math.PI*i/count;
            Location at=r.center.clone().add(Math.cos(angle)*8,1,Math.sin(angle)*8);
            LivingEntity mob=(LivingEntity)r.center.getWorld().spawnEntity(at,type);
            mob.setRemoveWhenFarAway(false);
            mob.setCustomName(c("&c"+r.tier+" &7- Fala "+r.wave));
            mob.getPersistentDataContainer().set(mobKey,PersistentDataType.STRING,r.owner.toString());
            r.mobs.add(mob.getUniqueId());
        }
        broadcast(r,"&cFala &f"+r.wave+"/"+max+"&c! Pokonaj wszystkie potwory.");
    }
    private void spawnBoss(Run r) {
        if(r.boss||r.finished)return;r.boss=true;
        ConfigurationSection sec=tier(r.tier);
        EntityType type=entityType(sec.getString("boss"),EntityType.HUSK);
        LivingEntity boss=(LivingEntity)r.center.getWorld().spawnEntity(r.center.clone().add(0,1,9),type);
        boss.setCustomNameVisible(true);boss.setCustomName(c(sec.getString("boss-name","&cBoss")));
        var attr=boss.getAttribute(Attribute.MAX_HEALTH);
        if(attr!=null){attr.setBaseValue(sec.getDouble("boss-health",100));boss.setHealth(Math.min(attr.getValue(),attr.getBaseValue()));}
        boss.setRemoveWhenFarAway(false);
        boss.getPersistentDataContainer().set(mobKey,PersistentDataType.STRING,r.owner.toString());
        r.mobs.add(boss.getUniqueId());
        broadcast(r,"&4BOSS! &cPokonaj strażnika, aby odblokować skrzynie.");
    }
    private EntityType entityType(String s,EntityType fallback){try{return EntityType.valueOf(s.toUpperCase(Locale.ROOT));}catch(Exception e){return fallback;}}
    private void broadcast(Run r,String m){for(UUID id:r.members){Player p=Bukkit.getPlayer(id);if(p!=null)msg(p,m);}}

    @EventHandler public void onMobDeath(EntityDeathEvent e) {
        String ownerId=e.getEntity().getPersistentDataContainer().get(mobKey,PersistentDataType.STRING);
        if(ownerId==null)return;
        UUID owner;try{owner=UUID.fromString(ownerId);}catch(Exception ex){return;}
        Run r=ownerRuns.get(owner);if(r==null)return;
        r.mobs.remove(e.getEntity().getUniqueId());e.getDrops().clear();e.setDroppedExp(0);
        if(r.mobs.isEmpty()){
            if(r.boss){
                Player killer=e.getEntity().getKiller();
                if(killer!=null&&r.members.contains(killer.getUniqueId()))giveReward(killer,tier(r.tier).getConfigurationSection("boss-reward"));
                unlockChests(r);
                broadcast(r,"&aBoss pokonany! Skrzynie zostały odblokowane.");
                // The run stays open for looting until owner exits or all members leave.
            } else {
                long delay=getConfig().getLong("settings.wave-delay-ticks",60);
                r.task=Bukkit.getScheduler().runTaskLater(this,()->spawnNextWave(r),delay);
            }
        }
    }

    private void unlockChests(Run r) {
        for(Location l:r.chests){
            if(l.getBlock().getState() instanceof Chest chest){
                chest.getPersistentDataContainer().remove(chestKey);
                chest.update();
                fillChest(chest.getBlockInventory(),tier(r.tier).getConfigurationSection("reward"));
            }
        }
    }
    private void fillChest(Inventory inv,ConfigurationSection rewards) {
        inv.clear();if(rewards==null)return;
        for(String key:rewards.getKeys(false)){
            Material m=Material.matchMaterial(key);if(m==null)continue;
            List<Integer> range=rewards.getIntegerList(key);
            int min=range.size()>0?range.get(0):1,max=range.size()>1?range.get(1):min;
            int amount=min+random.nextInt(Math.max(1,max-min+1));
            if(amount>0)inv.addItem(new ItemStack(m,amount));
        }
        // Randomize inventory slots.
        List<ItemStack> contents=new ArrayList<>();
        for(ItemStack it:inv.getContents())if(it!=null)contents.add(it);
        inv.clear();Collections.shuffle(contents);
        for(ItemStack it:contents){int slot=random.nextInt(inv.getSize());while(inv.getItem(slot)!=null)slot=(slot+1)%inv.getSize();inv.setItem(slot,it);}
    }
    private void giveReward(Player p,ConfigurationSection rewards) {
        if(rewards==null)return;
        for(String key:rewards.getKeys(false)){
            Material m=Material.matchMaterial(key);if(m==null)continue;
            List<Integer> range=rewards.getIntegerList(key);
            int min=range.size()>0?range.get(0):1,max=range.size()>1?range.get(1):min;
            int n=min+random.nextInt(Math.max(1,max-min+1));
            if(n>0)p.getInventory().addItem(new ItemStack(m,n));
        }
    }

    @EventHandler public void onPortal(PlayerInteractEvent e) {
        if(e.getAction()!=Action.RIGHT_CLICK_BLOCK||e.getClickedBlock()==null)return;
        for(String t:List.of("F","E","B","A","S","S+")){
            String path="portals."+t;
            if(!getConfig().contains(path+".world"))continue;
            World w=Bukkit.getWorld(getConfig().getString(path+".world"));
            if(w==null)continue;
            Location l=new Location(w,getConfig().getInt(path+".x"),getConfig().getInt(path+".y"),getConfig().getInt(path+".z"));
            if(l.getBlock().equals(e.getClickedBlock())){
                e.setCancelled(true);begin(e.getPlayer(),t,true);return;
            }
        }
    }

    @EventHandler public void onChestOpen(InventoryOpenEvent e) {
        if(!(e.getPlayer() instanceof Player p))return;
        InventoryHolder holder=e.getInventory().getHolder();
        if(!(holder instanceof Chest chest))return;
        String token=chest.getPersistentDataContainer().get(chestKey,PersistentDataType.STRING);
        if(token==null)return;
        Run r=playerRuns.get(p.getUniqueId());
        if(r==null||!token.startsWith(r.owner.toString()+":"+r.slot+":")){e.setCancelled(true);msg(p,"&cTo nie jest skrzynia Twojego lochu.");return;}
        if(!r.boss){e.setCancelled(true);msg(p,"&cNajpierw pokonaj bossa!");}
    }

    @EventHandler public void onPvp(EntityDamageByEntityEvent e) {
        if(!(e.getEntity() instanceof Player victim))return;
        Player attacker=null;
        if(e.getDamager() instanceof Player p)attacker=p;
        else if(e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p)attacker=p;
        if(attacker==null)return;
        Run vr=playerRuns.get(victim.getUniqueId()), ar=playerRuns.get(attacker.getUniqueId());
        if(vr==null&&ar==null)return;
        if(vr==null||ar==null||vr!=ar||!vr.invaders.contains(attacker.getUniqueId())&&!vr.invaders.contains(victim.getUniqueId())){
            e.setCancelled(true);return;
        }
        if(attacker.getUniqueId().equals(vr.owner)||victim.getUniqueId().equals(vr.owner)||vr.invaders.contains(attacker.getUniqueId())||vr.invaders.contains(victim.getUniqueId()))return;
        e.setCancelled(true);
    }

    @EventHandler public void onDeath(PlayerDeathEvent e) {
        Player p=e.getEntity();Run r=playerRuns.get(p.getUniqueId());if(r==null)return;
        e.setKeepInventory(false);e.setKeepLevel(false);
        // Full loot includes armor, offhand and storage; avoid duplicate vanilla armor drops.
        List<ItemStack> drops=new ArrayList<>();
        for(ItemStack it:p.getInventory().getContents())if(it!=null&&!it.getType().isAir())drops.add(it.clone());
        for(ItemStack it:p.getInventory().getArmorContents())if(it!=null&&!it.getType().isAir())drops.add(it.clone());
        ItemStack off=p.getInventory().getItemInOffHand();if(!off.getType().isAir())drops.add(off.clone());
        e.getDrops().clear();e.getDrops().addAll(drops);
        p.getInventory().clear();p.getInventory().setArmorContents(null);p.getInventory().setItemInOffHand(null);
        playerRuns.remove(p.getUniqueId());r.members.remove(p.getUniqueId());r.invaders.remove(p.getUniqueId());
        if(r.owner.equals(p.getUniqueId())){broadcast(r,"&cWłaściciel zginął. Instancja zostaje zamknięta.");cleanup(r,false);}
        else broadcast(r,"&c"+p.getName()+" zginął i stracił ekwipunek!");
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        Player p=e.getPlayer();Run r=playerRuns.remove(p.getUniqueId());
        if(r!=null){r.members.remove(p.getUniqueId());r.invaders.remove(p.getUniqueId());if(r.owner.equals(p.getUniqueId()))cleanup(r,false);}
    }
    @EventHandler public void onMove(PlayerMoveEvent e) {
        Run r=playerRuns.get(e.getPlayer().getUniqueId());if(r==null)return;
        if(e.getTo()==null)return;
        if(e.getTo().getWorld()!=r.center.getWorld()||e.getTo().distanceSquared(r.center)>24*24){
            e.setTo(e.getFrom());msg(e.getPlayer(),"&cNie możesz opuścić areny lochu.");
        }
    }

    private void teleportOut(Player p) {
        World w=Bukkit.getWorld(getConfig().getString("settings.exit-world","world"));
        if(w==null)w=Bukkit.getWorlds().get(0);
        p.teleport(new Location(w,getConfig().getDouble("settings.exit-x",0.5),getConfig().getDouble("settings.exit-y",80),getConfig().getDouble("settings.exit-z",0.5)));
    }
    private void cleanup(Run r,boolean teleport) {
        if(r.finished)return;r.finished=true;
        if(r.task!=null)r.task.cancel();
        for(UUID id:new HashSet<>(r.members)){
            Player p=Bukkit.getPlayer(id);playerRuns.remove(id);
            if(p!=null&&teleport)teleportOut(p);
        }
        for(UUID id:r.mobs){Entity ent=Bukkit.getEntity(id);if(ent!=null)ent.remove();}
        // Clear only generated arena volume; blocks are reset to air.
        World w=r.center.getWorld();int cx=r.center.getBlockX(),cy=r.center.getBlockY(),cz=r.center.getBlockZ();
        for(int x=-15;x<=15;x++)for(int z=-15;z<=15;z++)for(int y=-1;y<=5;y++){
            Block b=w.getBlockAt(cx+x,cy+y,cz+z);b.setType(Material.AIR,false);
        }
        ownerRuns.remove(r.owner);occupiedSlots.remove(r.slot);r.members.clear();r.mobs.clear();
    }

    @Override public List<String> onTabComplete(CommandSender s,Command c,String a,String[] args) {
        if(args.length==1)return Arrays.asList("enter","invite","join","invade","accept","leave","setportal","reload","end","list");
        if(args.length==2&&(args[0].equalsIgnoreCase("enter")||args[0].equalsIgnoreCase("setportal")))return Arrays.asList("F","E","B","A","S","S+");
        if(args.length==2&&List.of("invite","join","invade").contains(args[0].toLowerCase(Locale.ROOT)))return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return Collections.emptyList();
    }
}
