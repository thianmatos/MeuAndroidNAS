<?php
namespace thianmatos\MeuMineMobs;
use pocketmine\entity\EntitySizeInfo;
use pocketmine\entity\Living;
use pocketmine\entity\Location;
use pocketmine\entity\Zombie;
use pocketmine\entity\EntityFactory;
use pocketmine\entity\EntityDataHelper;
use pocketmine\nbt\tag\CompoundTag;
use pocketmine\world\World;
use pocketmine\entity\Villager;
use pocketmine\block\VanillaBlocks;
use pocketmine\event\entity\EntityDamageByEntityEvent;
use pocketmine\item\VanillaItems;
use pocketmine\math\Vector3;
use pocketmine\network\mcpe\protocol\types\entity\EntityIds;
use pocketmine\plugin\PluginBase;
use pocketmine\scheduler\ClosureTask;
/**
 * @main thianmatos\MeuMineMobs\Main
 * @api 5.53.0
 * @version 2.0.0
 * @name MeuMineMobs
 */
abstract class Mob extends Living{
    public function kind() : string{ return "mob"; }
}
class SkeletonMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::SKELETON; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(1.99, 0.6); }
    public function getName() : string{ return "Skeleton"; }
    public function kind() : string{ return "skeleton"; }
    public function getDrops() : array{ return [VanillaItems::BONE()->setCount(mt_rand(0,2)), VanillaItems::ARROW()->setCount(mt_rand(0,2))]; }
}
class SpiderMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::SPIDER; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.9, 1.4); }
    public function getName() : string{ return "Spider"; }
    public function kind() : string{ return "spider"; }
    public function getDrops() : array{ return [VanillaItems::STRING()->setCount(mt_rand(0,2))]; }
}
class CreeperMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::CREEPER; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(1.7, 0.6); }
    public function getName() : string{ return "Creeper"; }
    public function kind() : string{ return "creeper"; }
    public function getDrops() : array{ return [VanillaItems::GUNPOWDER()->setCount(mt_rand(0,2))]; }
}
class PigMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::PIG; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.9, 0.9); }
    public function getName() : string{ return "Pig"; }
    public function kind() : string{ return "pig"; }
    public function getDrops() : array{ return [VanillaItems::RAW_PORKCHOP()->setCount(mt_rand(1,3))]; }
}
class CowMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::COW; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(1.4, 0.9); }
    public function getName() : string{ return "Cow"; }
    public function kind() : string{ return "cow"; }
    public function getDrops() : array{ return [VanillaItems::RAW_BEEF()->setCount(mt_rand(1,3)), VanillaItems::LEATHER()->setCount(mt_rand(0,2))]; }
}
class ChickenMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::CHICKEN; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.7, 0.4); }
    public function getName() : string{ return "Chicken"; }
    public function kind() : string{ return "chicken"; }
    public function getDrops() : array{ return [VanillaItems::RAW_CHICKEN(), VanillaItems::FEATHER()->setCount(mt_rand(0,2))]; }
}
class SheepMob extends Mob{
    public static function getNetworkTypeId() : string{ return EntityIds::SHEEP; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(1.3, 0.9); }
    public function getName() : string{ return "Sheep"; }
    public function kind() : string{ return "sheep"; }
    public function getDrops() : array{ return [VanillaItems::RAW_MUTTON()->setCount(mt_rand(1,2))]; }
}

class CodMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:cod"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.3, 0.5); }
    public function getName() : string{ return "Cod"; }
    public function kind() : string{ return "cod"; }
}
class SalmonMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:salmon"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.4, 0.7); }
    public function getName() : string{ return "Salmon"; }
    public function kind() : string{ return "salmon"; }
}
class SquidMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:squid"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.8, 0.8); }
    public function getName() : string{ return "Squid"; }
    public function kind() : string{ return "squid"; }
}
class DolphinMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:dolphin"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.6, 0.9); }
    public function getName() : string{ return "Dolphin"; }
    public function kind() : string{ return "dolphin"; }
}
class TurtleMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:turtle"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.4, 1.2); }
    public function getName() : string{ return "Turtle"; }
    public function kind() : string{ return "turtle"; }
}
class HorseMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:horse"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(1.6, 1.4); }
    public function getName() : string{ return "Horse"; }
    public function kind() : string{ return "horse"; }
}
class WolfMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:wolf"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.85, 0.6); }
    public function getName() : string{ return "Wolf"; }
    public function kind() : string{ return "wolf"; }
}
class FoxMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:fox"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.7, 0.6); }
    public function getName() : string{ return "Fox"; }
    public function kind() : string{ return "fox"; }
}
class RabbitMob extends Mob{
    public static function getNetworkTypeId() : string{ return "minecraft:rabbit"; }
    protected function getInitialSizeInfo() : EntitySizeInfo{ return new EntitySizeInfo(0.5, 0.4); }
    public function getName() : string{ return "Rabbit"; }
    public function kind() : string{ return "rabbit"; }
}
class Main extends PluginBase{
    public function onEnable() : void{
        foreach([SkeletonMob::class, SpiderMob::class, CreeperMob::class, PigMob::class,
                CowMob::class, ChickenMob::class, SheepMob::class, CodMob::class, SalmonMob::class,
                SquidMob::class, DolphinMob::class, TurtleMob::class, HorseMob::class,
                WolfMob::class, FoxMob::class, RabbitMob::class] as $class){
            if(!EntityFactory::getInstance()->isRegistered($class)){
                EntityFactory::getInstance()->register($class,
                    function(World $world, CompoundTag $nbt) use ($class) : \pocketmine\entity\Entity{
                        return new $class(EntityDataHelper::parseLocation($nbt, $world), $nbt);
                    }, [$class]);
            }
        }
        $server = $this->getServer();
        $this->getScheduler()->scheduleRepeatingTask(new ClosureTask(function() use ($server) : void{
            foreach($server->getOnlinePlayers() as $player){
                $world = $player->getWorld();
                $time = $world->getTime() % 24000;
                $night = $time > 13000 && $time < 23000;
                $hostile = 0; $passive = 0;
                foreach($world->getEntities() as $e){
                    if($e instanceof Zombie) $hostile++;
                    if($e instanceof Mob){
                        if(in_array($e->kind(), ["skeleton","spider","creeper"])) $hostile++; else $passive++;
                    }
                }
                $pos = $player->getPosition();
                if($night && $hostile < 10 && mt_rand(0,2) === 0){
                    $this->spawnNear($world, $pos, ["zombie","zombie","skeleton","spider","creeper"][mt_rand(0,4)]);
                }
                if(!$night && $passive < 14 && mt_rand(0,3) === 0){
                    $this->spawnNear($world, $pos,
                        ["pig","cow","chicken","sheep","horse","wolf","fox","rabbit"][mt_rand(0,7)]);
                }
                if($passive < 20 && mt_rand(0,2) === 0){
                    $this->spawnAquatic($world, $pos);
                }
                foreach($world->getEntities() as $e){
                    $isZombie = $e instanceof Zombie;
                    if(!$isZombie && !$e instanceof Mob && !$e instanceof Villager) continue;
                    if(!$e->isAlive()) continue;
                    $kind = $isZombie ? "zombie" : ($e instanceof Villager ? "villager" : $e->kind());
                    $zp = $e->getPosition(); $pp = $player->getPosition();
                    $dx = $pp->x - $zp->x; $dz = $pp->z - $zp->z;
                    $d = sqrt($dx*$dx + $dz*$dz);
                    if($d > 48){ $e->flagForDespawn(); continue; }
                    $hostileKind = in_array($kind, ["zombie","skeleton","spider","creeper"]);
                    if($hostileKind && $d < 32){
                        if($kind === "creeper" && $d < 2.2){
                            $player->attack(new EntityDamageByEntityEvent($e, $player, EntityDamageByEntityEvent::CAUSE_ENTITY_EXPLOSION, 12));
                            $e->kill();
                            continue;
                        }
                        if($d > 1.6){
                            $speed = $kind === "spider" ? 0.24 : 0.16;
                            $e->setMotion(new Vector3($dx/$d*$speed, $e->getMotion()->y, $dz/$d*$speed));
                            $e->setRotation(rad2deg(atan2(-$dx, $dz)), 0);
                        } elseif(mt_rand(0,3) === 0){
                            $player->attack(new EntityDamageByEntityEvent($e, $player, EntityDamageByEntityEvent::CAUSE_ENTITY_ATTACK, 3));
                        }
                    } elseif(mt_rand(0,7) === 0){
                        $angle = mt_rand(0,628)/100;
                        $e->setMotion(new Vector3(cos($angle)*0.08, $e->getMotion()->y, sin($angle)*0.08));
                        $e->setRotation(rad2deg(atan2(-cos($angle), sin($angle))), 0);
                    }
                }
            }
        }), 10);
        $this->getScheduler()->scheduleDelayedTask(new ClosureTask(function() use ($server) : void{
            $this->tryBuildVillage($server);
        }), 100);
        $this->getLogger()->info("MeuMineMobs v2 ativo: zumbis, esqueletos, aranhas, creepers e animais.");
    }
    private int $villageTries = 0;
    private function tryBuildVillage($server) : void{
            $world = $server->getWorldManager()->getDefaultWorld();
            if($world === null) return;
            $marker = $this->getDataFolder() . "vilarejo.txt";
            if(file_exists($marker)) return;
            @mkdir($this->getDataFolder(), 0777, true);
            $spawn = $world->getSpawnLocation();
            $cx = (int)$spawn->x + 18; $cz = (int)$spawn->z + 18;
            for($chunkX = ($cx - 16) >> 4; $chunkX <= ($cx + 24) >> 4; $chunkX++){
                for($chunkZ = ($cz - 16) >> 4; $chunkZ <= ($cz + 24) >> 4; $chunkZ++){
                    try{ $world->orderChunkPopulation($chunkX, $chunkZ, null); }catch(\Throwable $e){}
                }
            }
            $ready = true;
            for($chunkX = ($cx - 16) >> 4; $chunkX <= ($cx + 24) >> 4; $chunkX++){
                for($chunkZ = ($cz - 16) >> 4; $chunkZ <= ($cz + 24) >> 4; $chunkZ++){
                    if(!$world->isChunkPopulated($chunkX, $chunkZ)) $ready = false;
                }
            }
            if(!$ready){
                $this->villageTries++;
                if($this->villageTries < 60){
                    $this->getScheduler()->scheduleDelayedTask(
                        new ClosureTask(function() use ($server) : void{
                            $this->tryBuildVillage($server);
                        }), 100);
                }
                return;
            }
            $houses = [[0,0],[14,2],[2,14],[16,16],[-12,10]];
            foreach($houses as $h){
                $this->buildHouse($world, $cx + $h[0], $cz + $h[1]);
            }
            for($i = -16; $i <= 24; $i++){
                $y = $this->safeY($world, $cx + $i, $cz + 7);
                $this->safeSet($world, $cx + $i, $y, $cz + 7, VanillaBlocks::GRAVEL());
                $y = $this->safeY($world, $cx + 7, $cz + $i);
                $this->safeSet($world, $cx + 7, $y, $cz + $i, VanillaBlocks::GRAVEL());
            }
            for($i = 0; $i < 6; $i++){
                $x = $cx + mt_rand(0, 16); $z = $cz + mt_rand(0, 16);
                $y = $this->safeY($world, $x, $z) + 1;
                $v = new Villager(new Location($x, $y, $z, $world, 0, 0));
                $v->spawnToAll();
            }
            foreach(["pig","cow","chicken","sheep","pig","cow"] as $kind){
                $this->spawnNear($world, new Vector3($cx + 7, 0, $cz + 7), $kind);
            }
            file_put_contents($marker, "vilarejo gerado\n");
            $this->getLogger()->info("Vilarejo gerado perto do spawn com moradores e animais.");
    }
    private function safeSet($world, int $x, int $y, int $z, $block) : void{
        try{ $world->setBlockAt($x, $y, $z, $block); }catch(\Throwable $e){}
    }
    private function safeY($world, int $x, int $z) : int{
        try{
            $y = $world->getHighestBlockAt($x, $z);
            if($y !== null) return $y;
        }catch(\Throwable $e){
        }
        return (int)$world->getSpawnLocation()->y;
    }
    private function buildHouse($world, int $x, int $z) : void{
        $baseY = $this->safeY($world, $x + 2, $z + 2) + 1;
        for($dx = 0; $dx < 5; $dx++){
            for($dz = 0; $dz < 5; $dz++){
                $this->safeSet($world, $x + $dx, $baseY - 1, $z + $dz, VanillaBlocks::COBBLESTONE());
                for($dy = 0; $dy < 3; $dy++){
                    $wall = $dx === 0 || $dx === 4 || $dz === 0 || $dz === 4;
                    if($wall){
                        $block = ($dy === 1 && ($dx === 2 || $dz === 2) && !($dx === 2 && $dz === 0))
                            ? VanillaBlocks::GLASS() : VanillaBlocks::OAK_PLANKS();
                        if($dx === 2 && $dz === 0 && $dy < 2) $block = VanillaBlocks::AIR();
                        $this->safeSet($world, $x + $dx, $baseY + $dy, $z + $dz, $block);
                    }
                }
                $this->safeSet($world, $x + $dx, $baseY + 3, $z + $dz, VanillaBlocks::OAK_PLANKS());
            }
        }
        $this->safeSet($world, $x + 2, $baseY, $z + 2, VanillaBlocks::GLOWSTONE());
    }
    private function spawnNear($world, $pos, string $kind) : void{
        $angle = mt_rand(0,628)/100;
        $dist = mt_rand(14,24);
        $x = $pos->x + cos($angle)*$dist;
        $z = $pos->z + sin($angle)*$dist;
        $y = $this->safeY($world, (int)$x, (int)$z) + 1;
        $loc = new Location($x, $y, $z, $world, 0, 0);
        $mob = null;
        switch($kind){
            case "zombie": $mob = new Zombie($loc); break;
            case "skeleton": $mob = new SkeletonMob($loc); break;
            case "spider": $mob = new SpiderMob($loc); break;
            case "creeper": $mob = new CreeperMob($loc); break;
            case "pig": $mob = new PigMob($loc); break;
            case "cow": $mob = new CowMob($loc); break;
            case "chicken": $mob = new ChickenMob($loc); break;
            case "sheep": $mob = new SheepMob($loc); break;
            case "horse": $mob = new HorseMob($loc); break;
            case "wolf": $mob = new WolfMob($loc); break;
            case "fox": $mob = new FoxMob($loc); break;
            case "rabbit": $mob = new RabbitMob($loc); break;
        }
        if($mob !== null) $mob->spawnToAll();
    }
    private function spawnAquatic($world, $pos) : void{
        for($try = 0; $try < 12; $try++){
            $x = (int)$pos->x + mt_rand(-28, 28);
            $z = (int)$pos->z + mt_rand(-28, 28);
            try{
                $y = $this->safeY($world, $x, $z);
                $block = $world->getBlockAt($x, $y, $z);
                if($block instanceof \pocketmine\block\Water){
                    $loc = new Location($x + 0.5, $y - 1, $z + 0.5, $world, 0, 0);
                    $kind = mt_rand(0, 4);
                    $mob = $kind === 0 ? new CodMob($loc)
                        : ($kind === 1 ? new SalmonMob($loc)
                        : ($kind === 2 ? new SquidMob($loc)
                        : ($kind === 3 ? new DolphinMob($loc) : new TurtleMob($loc))));
                    $mob->spawnToAll();
                    return;
                }
            }catch(\Throwable $e){
            }
        }
    }
}
