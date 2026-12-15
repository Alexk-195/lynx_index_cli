# lynx_index — Retrieval Eval Set (Linux kernel, 50 pairs)

Source project: `linux` (linux-7.0.6).  
Format: natural-language query an AI coding agent would type → expected file (kernel-relative path) + one-line rationale.

---

Pairs 41-50 were added in ticket 2691 (seed `2691`, strata 5 niche driver/arch files and 5 core-subsystem files; sampling is documented in `docs/evaluation.md`).

| # | Query | Keywords | Expected path | Note |
|---|-------|----------|---------------|------|
| 1 | ALSA driver for AudioTrak Prodigy 192 sound card with AK4114-based IEC958 SPDIF input and GPIO-controlled output switching | AudioTrak Prodigy 192 AK4114 IEC958 | `sound/pci/ice1712/prodigy192.c` | ICEnsemble VT1724 / Envy24HT lowlevel functions |
| 2 | USB serial driver for Infinity USB Unlimited Phoenix smartcard reader | Infinity USB Unlimited Phoenix smartcard | `drivers/usb/serial/iuu_phoenix.c` | IUU Phoenix ISO-7816 smartcard over USB |
| 3 | Debug string helpers for Cadence CDNSP USB controller TRB completion codes | cdnsp TRB completion code strings | `drivers/usb/cdns3/cdnsp-debug.h` | Maps COMP_* codes to human-readable strings |
| 4 | IBM S/390 early-boot SCLP driver that polls for service-signal interrupts before the full kernel is up | sclp early service signal interrupt wait | `drivers/s390/char/sclp_early_core.c` | Uses PSW wait loop; runs before sclp_init |
| 5 | GPIO driver for GE Intelligent Platforms FPGA-based GPIO on SBC610 and SBC310 boards | GE FPGA GPIO sbc610 sbc310 | `drivers/gpio/gpio-ge.c` | Supports gef,sbc610-gpio and ge,imp3a-gpio OF IDs |
| 6 | Main header for the b43legacy Broadcom 802.11b/g legacy wireless driver with MMIO register definitions | b43legacy MMIO register DMA PHY | `drivers/net/wireless/broadcom/b43legacy/b43legacy.h` | Covers DMA, PHY, SHM, MAC control offsets |
| 7 | Header for the TI ICSSG Industrial Ethernet IEP timer exposed as a PTP hardware clock | icssg IEP PTP hardware clock | `drivers/net/ethernet/ti/icssg/icss_iep.h` | Defines icss_iep_plat_data and register enum |
| 8 | Main module init and Rx/Tx path for the Intel FM10000 Ethernet switch host interface driver | fm10k Rx Tx PCI workqueue | `drivers/net/ethernet/intel/fm10k/fm10k_main.c` | Registers PCI driver; single driver workqueue |
| 9 | Queue management header for IBM eHEA Enterprise Host Ethernet Adapter defining WQE, SWQE, RWQE, and CQE structures | ehea WQE SWQE RWQE CQE | `drivers/net/ethernet/ibm/ehea/ehea_qmr.h` | eServer System p hardware queue layout |
| 10 | I2C adapter driver for the Nano River Technologies Viperboard USB multi-function device | viperboard i2c adapter USB | `drivers/i2c/busses/i2c-viperboard.c` | I2C-over-USB bridge; bus frequency via module param |
| 11 | MMIO read/write API header for the Intel Xe GPU DRM driver, including xe_mmio_wait32 and rmw helpers | xe_mmio_wait32 xe_mmio_read32 rmw | `drivers/gpu/drm/xe/xe_mmio.h` | Declares xe_mmio_read32, xe_mmio_write32, probe functions |
| 12 | ACPI driver that manages I/O APIC hotplug, registering IOAPICs added after boot via ACPI MADT | ioapic hotplug ACPI MADT gsi_base | `drivers/acpi/ioapic.c` | Uses acpi_pci_ioapic list; gsi_base tracking |
| 13 | Header for Samsung S5P/Exynos JPEG hardware codec V4L2 M2M driver with RGB-to-YCbCr coefficients | s5p jpeg exynos V4L2 YCbCr coefficients | `drivers/media/platform/samsung/s5p-jpeg/jpeg-core.h` | Covers S5P, Exynos3250, Exynos4 variants |
| 14 | IOVA bitmap implementation for iommufd used to track dirty I/O virtual address ranges for live migration | iova_bitmap iommufd dirty tracking | `drivers/iommu/iommufd/iova_bitmap.c` | Windowed page-pinning; iova_bitmap_set API |
| 15 | File that provides the sys_ni_syscall stub returning ENOSYS and COND_SYSCALL weak aliases for unimplemented syscalls | sys_ni_syscall COND_SYSCALL ENOSYS | `kernel/sys_ni.c` | Single source of truth for optional/removed syscalls |
| 16 | BPF selftest exercising the bpf_find_vma helper to locate the VMA for a task address and read its dentry name | find_vma bpf selftest | `tools/testing/selftests/bpf/prog_tests/find_vma.c` | Tests perf-event and uprobe attach paths |
| 17 | Workarounds for Cavium Octeon CN52XX QLM CDR circuit errata applied during MIPS network helper init | cn52xx QLM CDR errata octeon | `arch/mips/cavium-octeon/executive/cvmx-helper-errata.c` | Disables 2nd-order CDR via JTAG shift |
| 18 | x86 TSC synchronization check across CPUs at boot that detects counter skew and disables the TSC clocksource | tsc sync warp tsc_adjust | `arch/x86/kernel/tsc_sync.c` | Point-to-point warp check; tsc_adjust per-CPU |
| 19 | RISC-V architecture hook for the membarrier syscall that emits smp_mb when switching mm between processes | membarrier riscv switch_mm | `arch/riscv/include/asm/membarrier.h` | membarrier_arch_switch_mm; SYNC_CORE case |
| 20 | m68k raw I/O macros for byte and big/little-endian word/longword reads and writes to memory-mapped device registers | m68k raw io in_8 out_be16 | `arch/m68k/include/asm/raw_io.h` | in_8/out_be16 etc.; Atari ROM port ISA adapter |
| 21 | Core CFS fair-class scheduler: enqueue/dequeue by virtual runtime and pick_next_task selection of the leftmost task | pick_next_task enqueue_entity vruntime CFS | `kernel/sched/fair.c` | Central scheduler subsystem (not device-specific) |
| 22 | Tree RCU implementation driving grace-period detection and quiescent-state reporting across CPUs | rcu_gp_kthread rcu_report_qs quiescent grace period | `kernel/rcu/tree.c` | rcu_gp_kthread, rcu_report_qs |
| 23 | SLUB slab allocator object alloc/free fast and slow paths with per-CPU partial lists | slub kmem_cache_alloc partial per-cpu | `mm/slub.c` | kmem_cache_alloc/free internals |
| 24 | Buddy page allocator managing free-lists, zone watermarks and fallback in __alloc_pages | __alloc_pages watermark zone buddy | `mm/page_alloc.c` | Core physical page allocation |
| 25 | VFS pathname resolution and symlink walking that turns a path string into a dentry | path_lookupat walk_component symlink | `fs/namei.c` | path_lookupat, walk_component |
| 26 | Directory entry cache hash table with dentry lookup and LRU reclaim | d_lookup dput shrink_dcache | `fs/dcache.c` | d_lookup, dput, shrink_dcache |
| 27 | ext4 inode address-space operations, block mapping and extent-based writeback | ext4_map_blocks extent writepages | `fs/ext4/inode.c` | ext4_map_blocks, writepages |
| 28 | TCP receive path processing incoming segments, ACKs and congestion-control state | tcp_rcv_established sack congestion | `net/ipv4/tcp_input.c` | tcp_rcv_established, sack handling |
| 29 | nftables netlink control-plane API for tables, chains, rules and sets | nf_tables_newrule nftables chain set | `net/netfilter/nf_tables_api.c` | nf_tables_newrule etc. |
| 30 | futex syscall implementation with hashed wait queues, requeue and priority inheritance | futex requeue pi hash wait | `kernel/futex/core.c` | futex_wait/wake, PI futex |
| 31 | epoll event polling: ready list, callback wakeups and epoll_wait timeout handling | ep_poll epoll_wait ready list | `fs/eventpoll.c` | ep_poll, ep_item_poll |
| 32 | mutex lock slowpath with optimistic MCS spinning and wait-list handoff | mutex slowpath optimistic spin MCS | `kernel/locking/mutex.c` | __mutex_lock_slowpath |
| 33 | Concurrency-managed per-CPU workqueue worker pools and work item dispatch | process_one_work worker_thread workqueue | `kernel/workqueue.c` | worker_thread, process_one_work |
| 34 | cgroup core: hierarchy management, css association and the cgroupfs interface | css_set cgroup hierarchy | `kernel/cgroup/cgroup.c` | cgroup_mkdir, css_set handling |
| 35 | SELinux LSM hook implementations enforcing the access-vector policy on syscalls | selinux_inode_permission access vector hooks | `security/selinux/hooks.c` | selinux_inode_permission etc. |
| 36 | virtio_net paravirtualized network driver doing Rx/Tx over virtqueues | virtio_net start_xmit receive_buf NAPI | `drivers/net/virtio_net.c` | start_xmit, receive_buf, NAPI |
| 37 | Main KVM x86 vCPU run loop with MSR/CPUID emulation and guest exit handling | kvm vcpu run MSR CPUID emulation | `arch/x86/kvm/x86.c` | kvm_arch_vcpu_ioctl_run |
| 38 | io_uring core: submission/completion ring buffers, SQE dispatch and task work | io_submit_sqes io_uring_enter SQE | `io_uring/io_uring.c` | io_submit_sqes, io_uring_enter |
| 39 | Signal generation and delivery: dequeue_signal, sigaction handling and fatal signals | get_signal dequeue_signal do_send_sig_info | `kernel/signal.c` | get_signal, do_send_sig_info |
| 40 | ELF executable loader that maps program segments and sets up the initial process stack | load_elf_binary create_elf_tables | `fs/binfmt_elf.c` | load_elf_binary, create_elf_tables |
| 41 | Amlogic Meson AIU audio output unit ASoC driver with a mux that selects the SPDIF source between SPDIF and I2S | aiu_spdif_encode_sel aiu_cpu_dapm_widgets SPDIF Meson AIU | `sound/soc/meson/aiu.c` | |
| 42 | SPI NOR flash controller driver for NXP SPIFI with memory mapped mode | nxp_spifi memory_mode SPIFI_STAT readb_poll_timeout | `drivers/mtd/spi-nor/controllers/nxp-spifi.c` | |
| 43 | Register definitions and access macros for the SMC91C94 Ethernet chipset | smc9194 SMC91C94 register macros | `drivers/net/ethernet/smsc/smc9194.h` | |
| 44 | libata driver for JMicron controllers that checks which ports are PATA or SATA before reset | jmicron_pre_reset port_type pata_jmicron JMicron | `drivers/ata/pata_jmicron.c` | |
| 45 | Qualcomm LPASS HDMI DAI operations that set hardware parameters with channel status and sampling frequency | lpass_hdmi_daiops_hw_params lpass_sstream_ctl ch_sts_buf lpass hdmi | `sound/soc/qcom/lpass-hdmi.c` | |
| 46 | Internal block layer header with the flush queue structure and queue freeze and enter helpers | blk_flush_queue blk_queue_enter bio_queue_enter is_flush_rq | `block/blk.h` | |
| 47 | io_uring zero copy receive area setup using dmabuf or user memory and the page pool | io_zcrx_ifq io_import_dmabuf io_zcrx_area net_iov | `io_uring/zcrx.c` | |
| 48 | AFS file server client RPC calls to fetch status and data and create files with XDR decoding | afs_fs_fetch_status afs_deliver_fs_fetch_data xdr_decode_AFSFid | `fs/afs/fsclient.c` | |
| 49 | TCP Authentication Option key lookup and traffic key calculation | tcp_ao_calc_traffic_key tcp_ao_do_lookup tcp_ao_key | `net/ipv4/tcp_ao.c` | |
| 50 | NFS server RDMA transport send context allocation and encoding of the write chunk and read list | svc_rdma_send_ctxt svc_rdma_post_send svc_rdma_encode_write_chunk | `net/sunrpc/xprtrdma/svc_rdma_sendto.c` | |
