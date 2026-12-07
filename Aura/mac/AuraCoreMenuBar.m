#import <AppKit/AppKit.h>

@interface AuraCoreMenuBar : NSObject <NSApplicationDelegate>
@property(nonatomic, strong) NSStatusItem *statusItem;
@property(nonatomic, strong) NSTask *server;
@property(nonatomic, strong) NSTimer *timer;
@property(nonatomic, assign) BOOL active;
@property(nonatomic, assign) BOOL restarting;
@end

@implementation AuraCoreMenuBar

- (void)applicationDidFinishLaunching:(NSNotification *)notification {
  (void)notification;
  [NSApp setActivationPolicy:NSApplicationActivationPolicyAccessory];
  self.statusItem = [[NSStatusBar systemStatusBar]
      statusItemWithLength:NSVariableStatusItemLength];
  NSMenu *menu = [[NSMenu alloc] init];
  NSMenuItem *state = [[NSMenuItem alloc] initWithTitle:@"AuraCore is connecting …"
                                                action:nil
                                         keyEquivalent:@""];
  state.tag = 100;
  [menu addItem:state];
  [menu addItem:[NSMenuItem separatorItem]];
  [menu addItem:[self item:@"Open AuraCore" action:@selector(openDashboard:)]];
  [menu addItem:[self item:@"Start server" action:@selector(startServer:)]];
  [menu addItem:[self item:@"Restart server" action:@selector(restartServer:)]];
  [menu addItem:[self item:@"Stop server" action:@selector(stopServer:)]];
  [menu addItem:[NSMenuItem separatorItem]];
  [menu addItem:[self item:@"Quit AuraCore" action:@selector(quitAuraCore:)]];
  self.statusItem.menu = menu;
  [self refreshStatus];
  self.timer = [NSTimer scheduledTimerWithTimeInterval:2.0
                                               target:self
                                             selector:@selector(refreshStatus)
                                             userInfo:nil
                                              repeats:YES];
  [self startServer:nil];
}

- (NSMenuItem *)item:(NSString *)title action:(SEL)action {
  NSMenuItem *item = [[NSMenuItem alloc] initWithTitle:title action:action keyEquivalent:@""];
  item.target = self;
  return item;
}

- (void)refreshStatus {
  NSURL *url = [NSURL URLWithString:@"http://127.0.0.1:8989/api/v1/link/info"];
  [[[NSURLSession sharedSession] dataTaskWithURL:url
                              completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
    (void)data; (void)error;
    NSInteger code = [(NSHTTPURLResponse *)response statusCode];
    dispatch_async(dispatch_get_main_queue(), ^{
      self.active = code >= 200 && code < 300;
      NSMenuItem *state = [self.statusItem.menu itemWithTag:100];
      state.title = self.active ? @"AuraCore running" : @"AuraCore stopped";
      self.statusItem.button.image = [self statusImage:self.active];
      self.statusItem.button.toolTip = self.active ? @"AuraCore is running" : @"AuraCore has stopped";
      if (self.restarting && !self.active) {
        self.restarting = NO;
        [self startServer:nil];
      }
    });
  }] resume];
}

- (NSImage *)statusImage:(BOOL)active {
  NSImage *image = [[NSImage alloc] initWithSize:NSMakeSize(18, 18)];
  [image lockFocus];
  [[NSColor.labelColor colorWithAlphaComponent:0.95] setFill];
  CGFloat heights[] = {5, 10, 15, 10, 6};
  for (NSInteger i = 0; i < 5; i++) {
    NSRect bar = NSMakeRect(1 + i * 3, (18 - heights[i]) / 2, 2, heights[i]);
    [[NSBezierPath bezierPathWithRoundedRect:bar xRadius:1 yRadius:1] fill];
  }
  [(active ? NSColor.systemGreenColor : NSColor.systemGrayColor) setFill];
  [[NSBezierPath bezierPathWithOvalInRect:NSMakeRect(12, 0, 6, 6)] fill];
  [image unlockFocus];
  image.template = NO;
  return image;
}

- (void)startServer:(id)sender {
  (void)sender;
  if (self.server && self.server.isRunning) return;
  NSURL *appURL = NSBundle.mainBundle.bundleURL;
  NSString *path = [[appURL URLByAppendingPathComponent:@"Contents/MacOS/AuraCoreServer"] path];
  NSTask *task = [[NSTask alloc] init];
  task.executableURL = [NSURL fileURLWithPath:path];
  task.arguments = @[@"-open", @"never"];
  NSMutableDictionary *environment = [NSProcessInfo.processInfo.environment mutableCopy];
  environment[@"AURACORE_SUPERVISED"] = @"1";
  task.environment = environment;
  task.terminationHandler = ^(NSTask *finished) {
    dispatch_async(dispatch_get_main_queue(), ^{
      if (self.server == finished) self.server = nil;
      if (self.restarting) [self startServer:nil];
    });
  };
  NSError *error = nil;
  [task launchAndReturnError:&error];
  if (!error) self.server = task;
}

- (void)stopServer:(id)sender {
  (void)sender;
  if (self.server.isRunning) [self.server terminate];
}

- (void)restartServer:(id)sender {
  (void)sender;
  if (!self.server.isRunning) { [self startServer:nil]; return; }
  self.restarting = YES;
  [self.server terminate];
}

- (void)openDashboard:(id)sender {
  (void)sender;
  [[NSWorkspace sharedWorkspace] openURL:[NSURL URLWithString:@"http://127.0.0.1:8989"]];
}

- (void)quitAuraCore:(id)sender {
  (void)sender;
  self.restarting = NO;
  if (self.server.isRunning) [self.server terminate];
  [NSApp terminate:nil];
}

- (void)applicationWillTerminate:(NSNotification *)notification {
  (void)notification;
  [self.timer invalidate];
  if (self.server.isRunning) [self.server terminate];
}
@end

int main(int argc, const char *argv[]) {
  @autoreleasepool {
    NSApplication *app = [NSApplication sharedApplication];
    AuraCoreMenuBar *delegate = [[AuraCoreMenuBar alloc] init];
    app.delegate = delegate;
    [app run];
  }
  return 0;
}
