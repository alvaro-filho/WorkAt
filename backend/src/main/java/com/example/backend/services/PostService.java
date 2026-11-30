package com.example.backend.services;

import com.example.backend.config.BusinessTime;
import com.example.backend.dto.PostResponse;
import com.example.backend.dto.UserSummary;
import com.example.backend.models.Post;
import com.example.backend.models.PostImage;
import com.example.backend.models.PostKind;
import com.example.backend.models.PostReaction;
import com.example.backend.models.Project;
import com.example.backend.models.ProjectType;
import com.example.backend.models.Task;
import com.example.backend.models.TaskFile;
import com.example.backend.models.User;
import com.example.backend.repositories.PostImageRepository;
import com.example.backend.repositories.PostReactionRepository;
import com.example.backend.repositories.PostRepository;
import com.example.backend.repositories.TaskFileRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Publicações (substituem a antiga vitrine). Duas formas de publicar:
 * - WIP automático: com a opção ligada no projeto, cada imagem enviada numa tarefa vira um WIP
 *   (envios do mesmo autor na mesma tarefa em até 30 min se juntam numa publicação só);
 * - post avulso, estilo X, com ou sem uma imagem de tarefa ligada ("Publicar como post").
 *
 * A visibilidade é sempre calculada na hora (isPublic): projeto que volta a ser privado ou ganha NDA esconde
 * as publicações sem apagá-las.
 */
@Service
public class PostService {

    static final int WIP_GROUP_MINUTES = 30;
    static final int MAX_TITLE = 150;
    static final int MAX_SUBTITLE = 2000;
    static final long MAX_IMAGE_BYTES = 50L * 1024 * 1024;
    static final int MAX_FEED_PAGE = 50;
    /** Post avulso: até 6 imagens. WIPs de projeto não têm limite (cada etapa fica registrada). */
    public static final int MAX_STANDALONE_IMAGES = 6;
    static final Map<String, String> IMAGE_TYPES = Map.of(
            "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg", "webp", "image/webp", "gif", "image/gif");

    private final PostRepository postRepository;
    private final PostImageRepository imageRepository;
    private final TaskFileRepository fileRepository;
    private final ProjectAccessService access;
    private final FileStorage storage;

    private PostReactionRepository reactionRepository;
    private com.example.backend.repositories.PostCommentRepository commentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCommentRepository(com.example.backend.repositories.PostCommentRepository commentRepository) {
        this.commentRepository = commentRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReactionRepository(PostReactionRepository reactionRepository) {
        this.reactionRepository = reactionRepository;
    }

    public PostService(PostRepository postRepository, PostImageRepository imageRepository,
                       TaskFileRepository fileRepository, ProjectAccessService access, FileStorage storage) {
        this.postRepository = postRepository;
        this.imageRepository = imageRepository;
        this.fileRepository = fileRepository;
        this.access = access;
        this.storage = storage;
    }

    // ---- Regras de visibilidade ----

    /** NDA ativo: corporativo com NDA ligado e sem data de liberação alcançada. */
    public static boolean ndaBlocks(Project project) {
        return project != null && project.getType() == ProjectType.CORPORATE && project.isNdaEnabled()
                && (project.getNdaReleaseDate() == null || project.getNdaReleaseDate().isAfter(BusinessTime.today()));
    }

    /** Projeto aberto ao público: WIP automático ligado, sem NDA ativo e diretor sem suspensão ou banimento. */
    public static boolean isProjectPublic(Project project) {
        return isProjectPublicContent(project)
                && (project.getCreatedByUser() == null
                    || (!project.getCreatedByUser().isBlocked() && project.getCreatedByUser().isTrusted()));
    }

    /** As regras do projeto (WIP automático e NDA), sem olhar a situação da conta do diretor. */
    public static boolean isProjectPublicContent(Project project) {
        return project != null && project.isAutoWip() && !ndaBlocks(project);
    }

    /** Espelha a consulta PostRepository.findPublicFeed: conteúdo público e autor sem suspensão ou banimento. */
    public static boolean isPublic(Post post) {
        if (post.isPendingReview() || (post.getAuthor() != null && post.getAuthor().isBlocked())) {
            return false;
        }
        Project project = post.getProject();
        if (project != null && project.getCreatedByUser() != null && project.getCreatedByUser().isBlocked()) {
            return false;
        }
        return isPublicContent(post);
    }

    /** O conteúdo é público pelas regras de projeto e NDA (o painel de administração enxerga só isso). */
    public static boolean isPublicContent(Post post) {
        Project project = post.getProject();
        if (project == null) {
            return true;
        }
        if (post.getKind() == PostKind.STANDALONE) {
            return !ndaBlocks(project);
        }
        return isProjectPublicContent(project) && (post.getTask() == null || !post.getTask().isHiddenFromPublic());
    }

    /** Opcional: avisa o administrador quando chega publicação de conta nova para aprovar. */
    private ModerationNotifier moderationNotifier;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setModerationNotifier(ModerationNotifier moderationNotifier) {
        this.moderationNotifier = moderationNotifier;
    }

    private Post pendingNotice(Post saved) {
        if (saved.isPendingReview() && moderationNotifier != null) {
            moderationNotifier.pendingPost(saved);
        }
        return saved;
    }

    /** Opcional: o administrador vê o conteúdo público de contas suspensas (nunca o privado ou sob NDA). */
    private AdminAccess adminAccess;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdminAccess(AdminAccess adminAccess) {
        this.adminAccess = adminAccess;
    }

    public boolean canView(Post post, User viewer) {
        return isPublic(post)
                || (adminAccess != null && adminAccess.isAdmin(viewer) && isPublicContent(post))
                || ProjectAccessService.sameUser(post.getAuthor(), viewer)
                || (post.getProject() != null && viewer != null && access.roleOf(post.getProject(), viewer).isPresent());
    }

    // ---- Leitura ----

    @Transactional(readOnly = true)
    public List<PostResponse> feed(Long before, Integer limit) {
        return feed(before, limit, null);
    }

    @Transactional(readOnly = true)
    public List<PostResponse> feed(Long before, Integer limit, User viewer) {
        int size = limit == null || limit < 1 ? 20 : Math.min(limit, MAX_FEED_PAGE);
        long cursor = before == null ? Long.MAX_VALUE : before;
        List<Post> page = postRepository.findPublicFeed(cursor, BusinessTime.today(), PageRequest.of(0, size)).stream()
                // Toda publicação do feed tem imagem: o aviso de projeto aberto mostra as imagens que o projeto
                // tinha quando foi aberto; aberto sem imagem, fica fora (o primeiro WIP já apresenta o projeto).
                .filter(post -> !post.getImages().isEmpty())
                .toList();
        return toResponses(page, viewer);
    }

    /** Publicações de alguém que o visitante pode ver (o próprio autor vê todas). */
    @Transactional(readOnly = true)
    public List<Post> visibleByAuthor(User author, User viewer) {
        return postRepository.findByAuthorOrderByIdDesc(author).stream()
                .filter(post -> canView(post, viewer))
                .toList();
    }

    /** Publicações do projeto que o visitante pode ver, mais novas primeiro. */
    @Transactional(readOnly = true)
    public List<Post> visibleInProject(Project project, User viewer) {
        return postRepository.findByProjectOrderByIdDesc(project).stream()
                .filter(post -> canView(post, viewer))
                .toList();
    }

    /** Capa de um projeto público: a imagem mais recente das publicações públicas dele. */
    @Transactional(readOnly = true)
    public Optional<String> coverOf(Project project) {
        // Capa escolhida pelo diretor, se ainda é uma imagem visível do projeto.
        if (project.getCoverFileId() != null) {
            Optional<TaskFile> chosen = fileRepository.findById(project.getCoverFileId())
                    .filter(file -> file.getTask() != null && file.getTask().getProject() != null
                            && project.getId().equals(file.getTask().getProject().getId())
                            && !file.getTask().isHiddenFromPublic()
                            && TaskFileService.isPreviewableImage(file.getContentType()));
            if (chosen.isPresent()) {
                return Optional.of("/api/v1/projects/" + project.getId() + "/public/files/" + chosen.get().getId());
            }
        }
        return postRepository.findByProjectOrderByIdDesc(project).stream()
                .filter(PostService::isPublic)
                .filter(post -> !post.getImages().isEmpty())
                .findFirst()
                .map(post -> imageUrl(post, post.getImages().get(post.getImages().size() - 1)));
    }

    /** Data da publicação pública mais recente do projeto (ordena o portfólio e o Explorar). */
    @Transactional(readOnly = true)
    public Optional<LocalDateTime> lastPublicActivity(Project project) {
        return postRepository.findByProjectOrderByIdDesc(project).stream()
                .filter(PostService::isPublic)
                .map(Post::getCreatedAt)
                .filter(java.util.Objects::nonNull)
                .findFirst();
    }

    @Transactional(readOnly = true)
    public PostResponse get(Long postId, User viewer) {
        return toResponse(findVisible(postId, viewer), viewer);
    }

    @Transactional(readOnly = true)
    public ImageContent image(Long postId, Long imageId, User viewerOrNull) {
        Post post = findVisible(postId, viewerOrNull);
        PostImage image = post.getImages().stream()
                .filter(candidate -> candidate.getId().equals(imageId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Imagem não encontrada."));
        TaskFile file = image.getTaskFile();
        Resource content = storage.load(file != null ? file.getStoredName() : image.getStoredName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "O conteúdo da imagem não está mais no servidor."));
        return new ImageContent(content, file != null ? file.getContentType() : image.getContentType(),
                file != null ? file.getSizeBytes() : image.getSizeBytes(), isPublic(post));
    }

    // ---- Escrita ----

    @Transactional
    public Post createStandalone(User author, MultipartFile file, String title, String subtitle) {
        return createStandalone(author, file == null ? List.of() : List.of(file), title, subtitle);
    }

    /** Post avulso estilo X: de 1 a 6 imagens, título e subtítulo opcionais. */
    @Transactional
    public Post createStandalone(User author, List<MultipartFile> files, String title, String subtitle) {
        List<MultipartFile> images = files == null ? List.of()
                : files.stream().filter(file -> file != null && !file.isEmpty()).toList();
        if (images.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Escolha uma imagem para publicar.");
        }
        if (images.size() > MAX_STANDALONE_IMAGES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Uma publicação aceita até " + MAX_STANDALONE_IMAGES + " imagens. Para registrar mais etapas, use um projeto.");
        }
        List<String> extensions = new ArrayList<>();
        for (MultipartFile file : images) {
            if (file.getSize() > MAX_IMAGE_BYTES) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Cada imagem pode ter até 50 MB.");
            }
            String extension = TaskFileService.extensionOf(TaskFileService.cleanFileName(file.getOriginalFilename()));
            if (IMAGE_TYPES.get(extension) == null) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "As imagens precisam ser PNG, JPG, WEBP ou GIF.");
            }
            extensions.add(extension);
        }
        Post post = new Post();
        post.setAuthor(author);
        post.setKind(PostKind.STANDALONE);
        post.setPendingReview(!author.isTrusted());
        post.setTitle(cleanTitle(title));
        post.setSubtitle(cleanSubtitle(subtitle));
        for (int index = 0; index < images.size(); index++) {
            MultipartFile file = images.get(index);
            String extension = extensions.get(index);
            String storedName;
            try {
                storedName = storage.save(file.getInputStream(), extension);
            } catch (IOException exception) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Não foi possível salvar a imagem.");
            }
            post.addImage(PostImage.ofStored(storedName, IMAGE_TYPES.get(extension), file.getSize()));
        }
        return pendingNotice(postRepository.save(post));
    }

    /**
     * Editar as imagens de uma publicação. order = a ordem final, com o id de cada imagem que fica ou "n0", "n1"...
     * para as imagens novas (na ordem de added). As imagens que não aparecem saem.
     * Post avulso: de 1 a 6 imagens. Post de projeto (WIP e projeto aberto): as imagens vêm dos arquivos das
     * tarefas, então só dá para mudar a ordem. Conta sem confiança que inclui imagem volta para a aprovação.
     */
    @Transactional
    public Post updateImages(Long postId, User user, List<String> order, List<MultipartFile> added) {
        Post post = findVisible(postId, user);
        if (!ProjectAccessService.sameUser(post.getAuthor(), user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só quem publicou pode editar.");
        }
        List<MultipartFile> newFiles = added == null ? List.of()
                : added.stream().filter(file -> file != null && !file.isEmpty()).toList();
        boolean standalone = post.getKind() == PostKind.STANDALONE;
        java.util.Map<Long, PostImage> current = new java.util.LinkedHashMap<>();
        post.getImages().forEach(image -> current.put(image.getId(), image));
        List<String> tokens = order == null || order.isEmpty()
                ? current.keySet().stream().map(String::valueOf).toList() : order;

        List<Object> finalOrder = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String raw : tokens) {
            String token = raw == null ? "" : raw.trim();
            if (token.isEmpty() || !seen.add(token)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A ordem das imagens veio repetida ou vazia.");
            }
            if (token.startsWith("n")) {
                int index;
                try {
                    index = Integer.parseInt(token.substring(1));
                } catch (NumberFormatException e) {
                    index = -1;
                }
                if (index < 0 || index >= newFiles.size()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ordem das imagens inválida.");
                }
                finalOrder.add(newFiles.get(index));
            } else {
                PostImage image;
                try {
                    image = current.get(Long.parseLong(token));
                } catch (NumberFormatException e) {
                    image = null;
                }
                if (image == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uma das imagens não é desta publicação.");
                }
                finalOrder.add(image);
            }
        }
        long newCount = finalOrder.stream().filter(MultipartFile.class::isInstance).count();
        if (newCount != newFiles.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Toda imagem nova precisa estar na ordem.");
        }
        long kept = finalOrder.stream().filter(PostImage.class::isInstance).count();
        if (!standalone && (newCount > 0 || kept != current.size())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Nas publicações de projeto as imagens vêm das tarefas: aqui só dá para mudar a ordem.");
        }
        if (finalOrder.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A publicação precisa ter pelo menos uma imagem.");
        }
        if (standalone && finalOrder.size() > MAX_STANDALONE_IMAGES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Uma publicação aceita até " + MAX_STANDALONE_IMAGES + " imagens.");
        }
        List<String> extensions = validateImages(newFiles);

        // Sai o que não ficou (o arquivo próprio vai junto; arquivo de tarefa continua no projeto).
        java.util.Set<PostImage> keep = new java.util.HashSet<>();
        finalOrder.stream().filter(PostImage.class::isInstance).map(PostImage.class::cast).forEach(keep::add);
        List<String> toDelete = new ArrayList<>();
        post.getImages().removeIf(image -> {
            if (keep.contains(image)) {
                return false;
            }
            if (image.getStoredName() != null) {
                toDelete.add(image.getStoredName());
            }
            return true;
        });
        int position = 0;
        int newIndex = 0;
        for (Object item : finalOrder) {
            PostImage image;
            if (item instanceof PostImage existing) {
                image = existing;
            } else {
                MultipartFile file = (MultipartFile) item;
                String extension = extensions.get(newIndex++);
                String storedName;
                try {
                    storedName = storage.save(file.getInputStream(), extension);
                } catch (IOException exception) {
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Não foi possível salvar a imagem.");
                }
                image = PostImage.ofStored(storedName, IMAGE_TYPES.get(extension), file.getSize());
                post.addImage(image);
            }
            image.setPosition(position++);
        }
        post.getImages().sort(java.util.Comparator.comparingInt(PostImage::getPosition));
        boolean backToReview = newCount > 0 && !user.isTrusted();
        if (backToReview) {
            post.setPendingReview(true);
        }
        Post saved = postRepository.save(post);
        toDelete.forEach(storage::delete);
        return backToReview ? pendingNotice(saved) : saved;
    }

    /** Confere tamanho e tipo de cada imagem; devolve a extensão de cada uma. */
    private static List<String> validateImages(List<MultipartFile> images) {
        List<String> extensions = new ArrayList<>();
        for (MultipartFile file : images) {
            if (file.getSize() > MAX_IMAGE_BYTES) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Cada imagem pode ter até 50 MB.");
            }
            String extension = TaskFileService.extensionOf(TaskFileService.cleanFileName(file.getOriginalFilename()));
            if (IMAGE_TYPES.get(extension) == null) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "As imagens precisam ser PNG, JPG, WEBP ou GIF.");
            }
            extensions.add(extension);
        }
        return extensions;
    }

    // ---- Reações: curtir, republicar, salvar ----

    /** Liga ou desliga uma reação de quem está logado. Só em publicações que a pessoa consegue ver. */
    @Transactional
    public PostResponse react(Long postId, User user, PostReaction.Type type, boolean on) {
        if (reactionRepository == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Reações indisponíveis.");
        }
        Post post = findVisible(postId, user);
        Optional<PostReaction> existing = reactionRepository.findByPostAndUserAndType(post, user, type);
        if (on && existing.isEmpty()) {
            reactionRepository.save(PostReaction.of(post, user, type));
        } else if (!on) {
            existing.ifPresent(reactionRepository::delete);
        }
        reactionRepository.flush();
        return toResponse(post, user);
    }

    /** Publicações que alguém republicou (ou salvou), que o visitante pode ver, com a data da reação. */
    @Transactional(readOnly = true)
    public List<Map.Entry<Post, LocalDateTime>> reactedBy(User owner, PostReaction.Type type, User viewer) {
        if (reactionRepository == null) {
            return List.of();
        }
        return reactionRepository.findByUserAndTypeOrderByIdDesc(owner, type).stream()
                .filter(reaction -> canView(reaction.getPost(), viewer))
                .map(reaction -> Map.entry(reaction.getPost(), reaction.getCreatedAt()))
                .toList();
    }

    /** "Publicar como post": uma imagem de tarefa vira post avulso, mesmo com o projeto privado (mas não com NDA). */
    @Transactional
    public Post publishTaskFile(Long fileId, User user, String title, String subtitle) {
        TaskFile file = fileRepository.findById(fileId)
                .filter(candidate -> access.canSeeTask(candidate.getTask(), user))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Arquivo não encontrado."));
        Task task = file.getTask();
        access.ensureCanWorkOnTask(task, user);
        if (!TaskFileService.isPreviewableImage(file.getContentType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Só imagens PNG, JPG, WEBP ou GIF podem ser publicadas.");
        }
        if (ndaBlocks(task.getProject())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Este projeto está sob NDA: nada dele pode ser publicado antes da data de liberação.");
        }
        Post post = new Post();
        post.setAuthor(user);
        post.setKind(PostKind.STANDALONE);
        post.setPendingReview(!user.isTrusted());
        post.setProject(task.getProject());
        post.setTask(task);
        String cleanTitle = cleanTitle(title);
        post.setTitle(cleanTitle == null ? task.getTitle() : cleanTitle);
        post.setSubtitle(cleanSubtitle(subtitle));
        post.addImage(PostImage.ofTaskFile(file));
        return pendingNotice(postRepository.save(post));
    }

    @Transactional
    public Post update(Long postId, User user, String title, String subtitle, Boolean hiddenFromPortfolio) {
        Post post = findVisible(postId, user);
        if (!ProjectAccessService.sameUser(post.getAuthor(), user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só quem publicou pode editar.");
        }
        if (title != null || subtitle != null) {
            if (post.getKind() != PostKind.STANDALONE) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "O título de um WIP vem da tarefa: edite a tarefa.");
            }
            if (title != null) {
                post.setTitle(cleanTitle(title));
            }
            if (subtitle != null) {
                post.setSubtitle(cleanSubtitle(subtitle));
            }
        }
        if (hiddenFromPortfolio != null) {
            post.setHiddenFromPortfolio(hiddenFromPortfolio);
        }
        return postRepository.save(post);
    }

    /** Apaga a publicação. O arquivo da tarefa (se houver) continua no projeto. */
    @Transactional
    public void delete(Long postId, User user) {
        Post post = findVisible(postId, user);
        boolean projectOwner = post.getProject() != null && ProjectAccessService.isOwner(post.getProject(), user);
        if (!ProjectAccessService.sameUser(post.getAuthor(), user) && !projectOwner) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Só quem publicou ou o dono do projeto pode apagar.");
        }
        removePosts(List.of(post));
    }

    /** Chamado depois de salvar um arquivo de tarefa. Só imagem, e só com WIP automático ligado. */
    @Transactional
    public Optional<Post> recordWip(TaskFile file) {
        Task task = file.getTask();
        Project project = task.getProject();
        if (!project.isAutoWip() || task.isHiddenFromPublic()
                || !TaskFileService.isPreviewableImage(file.getContentType())) {
            return Optional.empty();
        }
        LocalDateTime since = LocalDateTime.now().minusMinutes(WIP_GROUP_MINUTES);
        Post post = postRepository
                .findFirstByAuthorAndTaskAndKindAndCreatedAtAfterOrderByIdDesc(file.getUploadedBy(), task,
                        PostKind.WIP, since)
                .orElseGet(() -> {
                    Post created = new Post();
                    created.setAuthor(file.getUploadedBy());
                    created.setKind(PostKind.WIP);
                    created.setPendingReview(!file.getUploadedBy().isTrusted());
                    created.setProject(project);
                    created.setTask(task);
                    return created;
                });
        post.addImage(PostImage.ofTaskFile(file));
        return Optional.of(pendingNotice(postRepository.save(post)));
    }

    /**
     * Aviso único "o projeto ficou público", com até 4 imagens recentes do projeto.
     * Não se repete se o dono desligar e ligar de novo.
     */
    @Transactional
    public Optional<Post> recordProjectPublished(Project project, User owner) {
        if (postRepository.existsByProjectAndKind(project, PostKind.PROJECT_PUBLISHED)) {
            return Optional.empty();
        }
        Post post = new Post();
        post.setAuthor(owner);
        post.setKind(PostKind.PROJECT_PUBLISHED);
        post.setPendingReview(!owner.isTrusted());
        post.setProject(project);
        fileRepository.findByTask_Project(project).stream()
                .filter(file -> TaskFileService.isPreviewableImage(file.getContentType()))
                .filter(file -> !file.getTask().isHiddenFromPublic())
                .sorted(Comparator.comparing(TaskFile::getCreatedAt).reversed())
                .limit(4)
                .forEach(file -> post.addImage(PostImage.ofTaskFile(file)));
        return Optional.of(pendingNotice(postRepository.save(post)));
    }

    /** Arquivos de tarefa apagados saem das publicações; publicação que fica sem imagem some (menos o aviso de projeto). */
    @Transactional
    public void detachTaskFiles(Collection<TaskFile> files) {
        if (files.isEmpty()) {
            return;
        }
        Set<Post> touched = new LinkedHashSet<>();
        for (PostImage image : imageRepository.findByTaskFileIn(files)) {
            Post post = image.getPost();
            post.getImages().remove(image);
            touched.add(post);
        }
        for (Post post : touched) {
            if (post.getImages().isEmpty() && post.getKind() != PostKind.PROJECT_PUBLISHED) {
                postRepository.delete(post);
            } else {
                postRepository.save(post);
            }
        }
        postRepository.flush();
    }

    @Transactional
    public void deleteAllForTask(Task task) {
        removePosts(keepStandalonePosts(postRepository.findByTask(task), task.getProject()));
    }

    @Transactional
    public void deleteAllForProject(Project project) {
        removePosts(keepStandalonePosts(postRepository.findByProject(project), project));
    }

    /**
     * Quando o projeto (ou a tarefa) some, os posts que o artista publicou ficam no portfólio dele:
     * as imagens viram cópias próprias do post e o post se desliga do projeto. WIPs e avisos somem.
     * Com NDA ativo nada é preservado (o post desligado viraria público). Devolve o que deve ser apagado.
     */
    private List<Post> keepStandalonePosts(List<Post> posts, Project project) {
        boolean nda = ndaBlocks(project);
        List<Post> remove = new ArrayList<>();
        for (Post post : posts) {
            if (post.getKind() != PostKind.STANDALONE || nda || !preserve(post)) {
                remove.add(post);
            }
        }
        return remove;
    }

    /** Copia as imagens que ainda apontam para arquivos da tarefa; false se nada sobrou. */
    private boolean preserve(Post post) {
        for (PostImage image : new ArrayList<>(post.getImages())) {
            TaskFile file = image.getTaskFile();
            if (file == null) {
                continue;
            }
            Resource content = storage.load(file.getStoredName()).orElse(null);
            if (content == null) {
                post.getImages().remove(image);
                continue;
            }
            String stored = file.getStoredName();
            String extension = stored.contains(".") ? stored.substring(stored.lastIndexOf('.') + 1) : "bin";
            try (InputStream input = content.getInputStream()) {
                image.setStoredName(storage.save(input, extension));
            } catch (IOException exception) {
                post.getImages().remove(image);
                continue;
            }
            image.setContentType(file.getContentType());
            image.setSizeBytes(file.getSizeBytes());
            image.setTaskFile(null);
        }
        if (post.getImages().isEmpty()) {
            return false;
        }
        post.setProject(null);
        post.setTask(null);
        postRepository.save(post);
        return true;
    }

    // ---- Apoio ----

    public PostResponse toResponse(Post post) {
        return toResponse(post, null);
    }

    public PostResponse toResponse(Post post, User viewer) {
        return toResponses(List.of(post), viewer).get(0);
    }

    /** Monta várias de uma vez: duas consultas para todas as contagens e reações, não uma por publicação. */
    @Transactional(readOnly = true)
    public List<PostResponse> toResponses(List<Post> posts, User viewer) {
        if (posts.isEmpty()) {
            return List.of();
        }
        List<Long> ids = posts.stream().map(Post::getId).filter(java.util.Objects::nonNull).toList();
        Map<Long, long[]> counts = new java.util.HashMap<>();
        Map<Long, Set<PostReaction.Type>> mine = new java.util.HashMap<>();
        Map<Long, Long> comments = new java.util.HashMap<>();
        if (commentRepository != null && !ids.isEmpty()) {
            for (Object[] row : commentRepository.countByPosts(ids)) {
                comments.put((Long) row[0], (Long) row[1]);
            }
        }
        if (reactionRepository != null && !ids.isEmpty()) {
            for (Object[] row : reactionRepository.countByPosts(ids)) {
                long[] value = counts.computeIfAbsent((Long) row[0], key -> new long[3]);
                value[((PostReaction.Type) row[1]).ordinal()] = (Long) row[2];
            }
            if (viewer != null) {
                for (Object[] row : reactionRepository.findMine(viewer, ids)) {
                    mine.computeIfAbsent((Long) row[0], key -> new java.util.HashSet<>()).add((PostReaction.Type) row[1]);
                }
            }
        }
        return posts.stream().map(post -> build(post,
                counts.getOrDefault(post.getId(), new long[3]),
                mine.getOrDefault(post.getId(), Set.of()),
                comments.getOrDefault(post.getId(), 0L))).toList();
    }

    private PostResponse build(Post post, long[] counts, Set<PostReaction.Type> mine, long commentCount) {
        Task task = post.getTask();
        Project project = post.getProject();
        String title = post.getTitle() != null ? post.getTitle()
                : task != null ? task.getTitle()
                : project != null ? project.getName() : null;
        String subtitle = post.getSubtitle() != null ? post.getSubtitle()
                : post.getKind() == PostKind.WIP && task != null ? task.getDescription()
                : post.getKind() == PostKind.PROJECT_PUBLISHED && project != null ? project.getDescription() : null;
        return new PostResponse(
                post.getId(),
                post.getKind(),
                labelOf(post),
                title,
                subtitle,
                UserSummary.from(post.getAuthor()),
                project == null ? null
                        : new PostResponse.ProjectRef(project.getId(), project.getName(), project.getType(),
                                post.getKind() == PostKind.PROJECT_PUBLISHED ? coverOf(project).orElse(null) : null),
                task == null ? null : new PostResponse.TaskRef(task.getId(), task.getTitle(), task.getStatus()),
                post.getImages().stream()
                        .map(image -> new PostResponse.ImageRef(image.getId(), imageUrl(post, image)))
                        .toList(),
                post.isHiddenFromPortfolio(),
                isPublic(post),
                post.getCreatedAt(),
                counts[PostReaction.Type.LIKE.ordinal()],
                counts[PostReaction.Type.REPOST.ordinal()],
                mine.contains(PostReaction.Type.LIKE),
                mine.contains(PostReaction.Type.REPOST),
                mine.contains(PostReaction.Type.SAVE),
                commentCount,
                PostCommentService.postCommentsOn(post),
                post.isPendingReview());
    }

    static String labelOf(Post post) {
        if (post.getKind() == PostKind.PROJECT_PUBLISHED) {
            return null;
        }
        boolean hasFinal = post.getImages().stream()
                .anyMatch(image -> image.getTaskFile() != null && image.getTaskFile().isFinalImage());
        if (hasFinal) {
            return "FINAL";
        }
        return post.getKind() == PostKind.WIP ? "WIP" : null;
    }

    private static String imageUrl(Post post, PostImage image) {
        return "/api/v1/posts/" + post.getId() + "/images/" + image.getId();
    }

    private Post findVisible(Long postId, User viewer) {
        return postRepository.findById(postId)
                .filter(post -> canView(post, viewer))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Publicação não encontrada."));
    }

    private void removePosts(List<Post> posts) {
        if (posts.isEmpty()) {
            return;
        }
        for (Post post : posts) {
            post.getImages().forEach(image -> storage.delete(image.getStoredName()));
        }
        postRepository.deleteAll(posts);
        postRepository.flush();
    }

    private static String cleanTitle(String title) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String clean = title.trim();
        if (clean.length() > MAX_TITLE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "O título deve ter no máximo 150 caracteres.");
        }
        return clean;
    }

    private static String cleanSubtitle(String subtitle) {
        if (subtitle == null || subtitle.isBlank()) {
            return null;
        }
        String clean = subtitle.trim();
        if (clean.length() > MAX_SUBTITLE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "O subtítulo deve ter no máximo 2000 caracteres.");
        }
        return clean;
    }

    public record ImageContent(Resource content, String contentType, long sizeBytes, boolean isPublic) {
    }
}
